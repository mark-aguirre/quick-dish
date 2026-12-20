package ph.quickdish.api.identity;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.common.web.TooManyRequestsException;
import ph.quickdish.api.identity.OverrideRequests.ManagerOverrideRequest;
import ph.quickdish.api.identity.OverrideViews.GrantOutcome;
import ph.quickdish.api.identity.OverrideViews.ManagerOverrideGrantView;

/**
 * Manager override: a cashier hands the terminal to a manager, the manager types their own email and password, and
 * the act that follows is recorded as the cashier's with the manager named as the approver.
 *
 * <p>Two halves. {@link #request} mints a grant — single use, five minutes, one permission, one requester — and
 * returns its token exactly once. {@link #require} is what every override-gated service calls: it checks the
 * caller's own permissions first, so a member who holds the act outright never sees a prompt and never touches the
 * grants table, and only then looks for a grant.
 *
 * <p>Every way of not holding a valid grant answers the same {@code override-invalid}, so a caller learns whether
 * it needs an override and never why someone else's token failed. The one distinction that is disclosed is
 * "missing entirely", which answers {@code override-required} naming the permission, because the console has to
 * know to open the dialog.
 */
@Service
public class OverrideService {

    /** Long enough for a manager to walk to the terminal, short enough that a forgotten grant is worthless. */
    static final Duration GRANT_TTL = Duration.ofMinutes(5);

    /** 32 random bytes as unpadded Base64url, the same shape as every other credential link here. */
    static final Pattern TOKEN_FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final int TOKEN_BYTES = 32;

    private static final Logger LOG = LoggerFactory.getLogger(OverrideService.class);
    private static final String INVALID_CREDENTIALS = "That manager's email or password is wrong.";
    private static final String NOT_A_MANAGER = "That person can't approve this.";
    private static final String FORBIDDEN = "Your account can't do this.";
    private static final String OVERRIDE_INVALID =
            "That manager approval can't be used. Ask a manager to approve again.";
    private static final String THROTTLED = "Too many failed approvals for this manager. Try again later.";

    private final StaffOverrideGrantRepository grants;
    private final StaffUserRepository users;
    private final StaffAccountService accounts;
    private final OverrideThrottle throttle;
    private final AuditTrail audit;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    OverrideService(StaffOverrideGrantRepository grants, StaffUserRepository users, StaffAccountService accounts,
            OverrideThrottle throttle, AuditTrail audit, Clock clock) {
        this.grants = grants;
        this.users = users;
        this.accounts = accounts;
        this.throttle = throttle;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * Mints a grant for the signed-in member on a manager's authority.
     *
     * @throws ApiProblemException 400 {@code override-not-overridable} when the permission can never be granted;
     *         401 when the manager's email or password is wrong or the account cannot sign in; 403 when the named
     *         person may not approve this
     * @throws TooManyRequestsException once the failed-credential budget for this manager is spent
     */
    @Transactional
    public GrantOutcome request(ManagerOverrideRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        CurrentStaff actor = CurrentStaff.current();
        StaffPermission permission = overridablePermission(request.permission());

        Optional<UUID> replayed = audit.grantedOverrideFor(request.clientRequestId());
        if (replayed.isPresent()) {
            return new GrantOutcome(replay(tenant, replayed.get()), false);
        }

        String email = request.managerEmail().strip().toLowerCase(Locale.ROOT);
        String throttleKey = OverrideThrottle.key(tenant.value(), email);
        Optional<Duration> blocked = throttle.blockedFor(throttleKey);
        if (blocked.isPresent()) {
            LOG.info("Manager override throttled permission={} requestedBy={}", permission, actor.userId());
            throw new TooManyRequestsException(THROTTLED, blocked.get().toSeconds() + 1);
        }

        Optional<StaffAccount> manager = accounts.verifyPassword(tenant, email, request.managerPassword());
        if (manager.isEmpty()) {
            throttle.recordFailure(throttleKey);
            LOG.info("Manager override refused: credentials permission={} requestedBy={}", permission,
                    actor.userId());
            throw new ApiProblemException(HttpStatus.UNAUTHORIZED, INVALID_CREDENTIALS);
        }
        throttle.reset(throttleKey);
        StaffAccount approver = manager.get();
        requireMayApprove(approver, permission, actor);

        String token = newToken();
        // Flushed, not merely saved: the audit row below names this grant through a foreign key and is written
        // with plain SQL in this same transaction, so the row has to exist in the database before it is named.
        StaffOverrideGrant grant = grants.saveAndFlush(StaffOverrideGrant.mint(tenant, permission,
                StaffCredentialTokens.digest(token), approver.id(), actor.userId(), clock.instant(), GRANT_TTL));
        audit.record(AuditEvent.MANAGER_OVERRIDE_GRANTED, grant.getId(), approver.displayName(),
                AuditDetails.of(AuditEvent.MANAGER_OVERRIDE_GRANTED)
                        .text("permission", permission.name())
                        .id("clientRequestId", request.clientRequestId())
                        .id("requestedBy", actor.userId())
                        .build(),
                null, grant.getId());
        LOG.info("Manager override granted grantId={} permission={} grantedBy={} requestedBy={}", grant.getId(),
                permission, approver.id(), actor.userId());
        return new GrantOutcome(new ManagerOverrideGrantView(grant.getId(), permission.name(),
                approver.displayName(), grant.getExpiresAt(), token), true);
    }

    /**
     * Requires the signed-in member to be allowed to perform one act, by their own permissions or by a grant.
     *
     * <p>The direct check comes first, so the normal path never reads the grants table and a member who holds the
     * act is never prompted. A caller who may only reach the act under an override and sent no token gets
     * {@code override-required} naming the permission; one who sent a token that does not stand up gets
     * {@code override-invalid} and a committed refusal row.
     *
     * @param overrideToken the {@code managerOverrideToken} from the request body, or null when it carried none
     * @return the grant that authorised the act, so the audit row can name the manager, or empty when the member
     *         held the permission outright
     * @throws ApiProblemException 403 {@code forbidden}, {@code override-required} or {@code override-invalid}
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<UUID> require(StaffPermission permission, String overrideToken) {
        CurrentStaff actor = CurrentStaff.current();
        if (requireReachable(permission, overrideToken)) {
            return Optional.empty();
        }
        return Optional.of(consume(permission, overrideToken, actor));
    }

    /**
     * The half of {@link #require} that needs no database: whether the caller holds the act outright, and
     * otherwise that they may reach it at all and brought a token of the right shape.
     *
     * <p>It exists for the acts whose write happens in a second transaction, after a provider call: those have to
     * refuse an unapprovable caller <em>before</em> the provider is touched, and spend the grant only in the
     * transaction that actually performs the act, so a rolled-back act leaves the grant spendable.
     *
     * @return true when the caller holds the permission outright and no grant is involved
     * @throws ApiProblemException 403 {@code forbidden} or {@code override-required}
     */
    public boolean requireReachable(StaffPermission permission, String overrideToken) {
        CurrentStaff actor = CurrentStaff.current();
        if (StaffPermissions.holds(actor.roles(), permission)) {
            return true;
        }
        if (!StaffPermissions.isOverridable(permission)) {
            LOG.info("Act refused: {} is not reachable by this account", permission);
            throw new ApiProblemException(HttpStatus.FORBIDDEN, FORBIDDEN);
        }
        if (overrideToken == null || overrideToken.isBlank()) {
            LOG.info("Manager override required permission={} actor={}", permission, actor.userId());
            throw new ApiProblemException(HttpStatus.FORBIDDEN,
                    "A manager must approve this " + readable(permission) + ".", "override-required");
        }
        return false;
    }

    // -------------------------------------------------------------------------------------------- internals

    /**
     * Spends a grant. The row is locked key-preservingly, so two attempts to spend one grant are serialised and
     * the audit row that names the grant is not blocked by the lock, and the granting manager's current standing
     * is checked again here: a manager demoted or deactivated inside the five-minute window cannot authorise
     * anything.
     */
    private UUID consume(StaffPermission permission, String overrideToken, CurrentStaff actor) {
        TenantId tenant = TenantContext.requireTenantId();
        if (!TOKEN_FORMAT.matcher(overrideToken).matches()) {
            deny(permission, null, "malformed");
            throw overrideInvalid();
        }
        Optional<StaffOverrideGrant> found =
                grants.lockByRestaurantIdAndTokenHash(tenant.value(), StaffCredentialTokens.digest(overrideToken));
        if (found.isEmpty()) {
            deny(permission, null, "unknown");
            throw overrideInvalid();
        }
        StaffOverrideGrant grant = found.get();
        String refusal = refusalReason(grant, permission, actor);
        if (refusal != null) {
            deny(permission, grant.getId(), refusal);
            throw overrideInvalid();
        }
        grant.markConsumed(clock.instant());
        grants.save(grant);
        audit.record(AuditEvent.MANAGER_OVERRIDE_USED, grant.getId(), null,
                AuditDetails.of(AuditEvent.MANAGER_OVERRIDE_USED).text("permission", permission.name()).build(),
                null, grant.getId());
        LOG.info("Manager override used grantId={} permission={} actor={}", grant.getId(), permission,
                actor.userId());
        return grant.getId();
    }

    /** Why this grant cannot be spent, or null when it can. The caller is told none of it. */
    private String refusalReason(StaffOverrideGrant grant, StaffPermission permission, CurrentStaff actor) {
        if (grant.getPermission() != permission) {
            return "wrong-permission";
        }
        if (!grant.getRequestedBy().equals(actor.userId())) {
            return "wrong-requester";
        }
        if (!grant.isSpendable(clock.instant())) {
            return "settled-or-expired";
        }
        Optional<StaffUser> manager = users.findByIdAndRestaurantId(grant.getGrantedBy(),
                grant.tenantId().value());
        if (manager.isEmpty() || !manager.get().isActive()) {
            return "approver-inactive";
        }
        StaffAccount approver = StaffAccount.from(manager.get());
        return mayApprove(approver, permission) ? null : "approver-demoted";
    }

    /**
     * Records a refusal in a transaction of its own, so it survives the rollback of the act it refused. That
     * rollback is the point: nothing was authorised, the grant stays spendable, and the only trace left is this
     * row.
     */
    private void deny(StaffPermission permission, UUID grantId, String reason) {
        audit.recordSeparately(AuditEvent.MANAGER_OVERRIDE_DENIED, grantId, null,
                AuditDetails.of(AuditEvent.MANAGER_OVERRIDE_DENIED)
                        .text("permission", permission.name())
                        .text("reason", reason)
                        .build(),
                grantId);
        LOG.info("Manager override denied permission={} reason={}", permission, reason);
    }

    /** The grant a replayed request key already minted, without a token: the client asks again with a fresh key. */
    private ManagerOverrideGrantView replay(TenantId tenant, UUID grantId) {
        StaffOverrideGrant grant = grants.findByIdAndRestaurantId(grantId, tenant.value())
                .orElseThrow(() -> new ApiProblemException(HttpStatus.CONFLICT,
                        "That approval is no longer available. Ask a manager to approve again."));
        String approver = users.findByIdAndRestaurantId(grant.getGrantedBy(), tenant.value())
                .map(StaffUser::getDisplayName)
                .orElse("");
        LOG.debug("Manager override request replayed grantId={}", grantId);
        return new ManagerOverrideGrantView(grant.getId(), grant.getPermission().name(), approver,
                grant.getExpiresAt(), null);
    }

    private void requireMayApprove(StaffAccount approver, StaffPermission permission, CurrentStaff actor) {
        if (approver.id().equals(actor.userId())) {
            // Unreachable in practice: a member who holds the permission never gets here. Refused anyway, because
            // an override is evidence that two people agreed.
            LOG.info("Manager override refused: a member cannot approve their own act");
            throw new ApiProblemException(HttpStatus.FORBIDDEN, NOT_A_MANAGER);
        }
        if (!mayApprove(approver, permission)) {
            LOG.info("Manager override refused: the named member may not approve permission={}", permission);
            throw new ApiProblemException(HttpStatus.FORBIDDEN, NOT_A_MANAGER);
        }
    }

    /** An approver must be allowed to authorise overrides and to perform the act itself, outright. */
    private static boolean mayApprove(StaffAccount approver, StaffPermission permission) {
        Set<StaffRole> roles = EnumSet.noneOf(StaffRole.class);
        approver.roles().forEach(name -> StaffRole.parse(name).ifPresent(roles::add));
        return StaffPermissions.holds(roles, StaffPermission.MANAGER_OVERRIDE_GRANT)
                && StaffPermissions.holds(roles, permission);
    }

    private static StaffPermission overridablePermission(String name) {
        return StaffPermission.parse(name)
                .filter(StaffPermissions::isOverridable)
                .orElseThrow(() -> new ApiProblemException(HttpStatus.BAD_REQUEST,
                        "That action can't be approved by a manager.", "override-not-overridable"));
    }

    private static ApiProblemException overrideInvalid() {
        return new ApiProblemException(HttpStatus.FORBIDDEN, OVERRIDE_INVALID, "override-invalid");
    }

    /** The permission as a cashier would read it in a dialog: "order refund", not "ORDER_REFUND". */
    private static String readable(StaffPermission permission) {
        return permission.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
