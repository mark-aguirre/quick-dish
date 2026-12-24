package ph.quickdish.api.identity;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.common.web.TooManyRequestsException;

/**
 * Locking a terminal between customers, and opening it again with a PIN or a badge code.
 *
 * <p>A lock is not a sign-out. The session, its access token and its refresh family all stay exactly as they
 * were; what the lock hides is the screen. {@link #unlock} therefore identifies nobody: it takes the member the
 * session already names, checks that the person at the terminal knows that member's code, and answers with
 * <strong>the same identity and the same roles</strong> the session was given. It cannot widen a permission, it
 * cannot name a role, and it cannot be used to become somebody else — a different person signs in.
 *
 * <p>Manager overrides are untouched by all of this. A drawer movement a cashier needs approving still mints a
 * single-use {@link StaffOverrideGrant} through {@link OverrideService}, attributable to the manager who typed
 * their own credentials; unlocking a screen is not an authority of any kind.
 *
 * <p>Every way of not getting in answers the same {@code 401}: a wrong code, a member who has no code set, and a
 * member whose account has gone since the screen was locked. A locked-out member gets {@code 429} with
 * {@code Retry-After}, because a terminal that keeps saying "wrong" with no reason is a support call.
 */
@Service
public class TerminalUnlockService {

    private static final Logger LOG = LoggerFactory.getLogger(TerminalUnlockService.class);

    static final String INVALID_CODE = "That code is wrong. Try again, or sign out and sign in.";
    private static final String LOCKED_OUT = "Too many wrong codes. Wait for the lockout, or sign out.";
    private static final String NOT_YOUR_CODE = "Your account can't set another member's terminal code.";

    private final StaffTerminalCredentialRepository credentials;
    private final StaffUserRepository users;
    private final StaffAccountService accounts;
    private final TerminalUnlockThrottle throttle;
    private final AuditTrail audit;
    private final Clock clock;

    TerminalUnlockService(StaffTerminalCredentialRepository credentials, StaffUserRepository users,
            StaffAccountService accounts, TerminalUnlockThrottle throttle, AuditTrail audit, Clock clock) {
        this.credentials = credentials;
        this.users = users;
        this.accounts = accounts;
        this.throttle = throttle;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * Sets a member's terminal code, replacing whatever they had and clearing any lockout.
     *
     * <p>A member may set their own with no extra permission — it grants them nothing they do not already hold —
     * and setting somebody else's is {@code STAFF_WRITE}, because issuing a colleague's first PIN is an act on
     * their account.
     *
     * @throws ApiProblemException {@code 400} for a code that is not 4 to 12 digits; {@code 403} when the caller
     *         may not set this member's code; {@code 404} for a member this restaurant does not have
     */
    @Transactional
    public CredentialState setPin(UUID staffId, UUID clientRequestId, String code) {
        Objects.requireNonNull(staffId, "staffId");
        TenantId tenant = TenantContext.requireTenantId();
        CurrentStaff actor = CurrentStaff.current();
        boolean self = actor.userId().equals(staffId);
        if (!self && !actor.holds(StaffPermission.STAFF_WRITE)) {
            LOG.info("Terminal code refused: a member may only set their own");
            throw new ApiProblemException(HttpStatus.FORBIDDEN, NOT_YOUR_CODE);
        }

        Optional<UUID> replay = audit.subjectOf(AuditEvent.TERMINAL_PIN_SET, clientRequestId);
        if (replay.isPresent() && replay.get().equals(staffId)) {
            LOG.debug("Terminal code set replayed");
            return state(tenant, staffId);
        }

        StaffUser member = users.findByIdAndRestaurantId(staffId, tenant.value())
                .orElseThrow(TerminalUnlockService::memberNotFound);
        if (member.getStatus() == StaffMemberStatus.DEACTIVATED) {
            // Their access was removed on purpose; a terminal code would be a way back to a locked screen.
            LOG.info("Terminal code refused: the account is deactivated memberId={}", staffId);
            throw memberNotFound();
        }
        String digest;
        try {
            digest = accounts.hashTerminalCode(code);
        } catch (IllegalArgumentException invalid) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "Use 4 to 12 digits for a terminal code.");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        StaffTerminalCredential credential = credentials
                .findByRestaurantIdAndStaffUserId(tenant.value(), staffId)
                .map(existing -> {
                    existing.replace(digest, actor.userId(), now);
                    return existing;
                })
                .orElseGet(() -> StaffTerminalCredential.issue(tenant, staffId, digest, actor.userId(), now));
        StaffTerminalCredential saved = credentials.saveAndFlush(credential);

        audit.record(AuditEvent.TERMINAL_PIN_SET, staffId, member.getDisplayName(),
                AuditDetails.of(AuditEvent.TERMINAL_PIN_SET).flag("setBySelf", self).build(),
                clientRequestId, null);
        LOG.info("Terminal code set memberId={} setBySelf={}", staffId, self);
        return new CredentialState(saved.getStaffUserId(), saved.getSetAt(), self, saved.getLockedUntil());
    }

    /**
     * Reopens the terminal for the member the session already names.
     *
     * @return that member's own profile: the same id, the same email, the same display name and the same roles
     *         the session already held
     * @throws ApiProblemException {@code 401} for a wrong code, a member with no code set, and a member whose
     *         account is gone — one refusal, so none of them can be told apart
     * @throws TooManyRequestsException while a lockout from earlier wrong codes is still running
     */
    // A refusal must not undo the count of it. The failure counter and the lockout are this method's whole
    // purpose on the unhappy path, and a rollback on the refusal that reports them would leave the row exactly as
    // it was: every wrong code would be the first wrong code, and the terminal could be guessed at for ever. The
    // refusals are all ApiProblemException, which TooManyRequestsException extends, so naming the parent covers
    // the wrong code, the lockout and the member who has no code — none of which writes anything else.
    @Transactional(noRollbackFor = ApiProblemException.class)
    public StaffProfile unlock(UUID clientRequestId, String code) {
        TenantId tenant = TenantContext.requireTenantId();
        CurrentStaff actor = CurrentStaff.current();
        StaffUser member = users.findByIdAndRestaurantId(actor.userId(), tenant.value())
                .filter(StaffUser::isActive)
                .orElseThrow(() -> {
                    accounts.spendDecoyVerification(code);
                    LOG.info("Terminal unlock refused: the account behind the session is no longer usable");
                    return invalidCode();
                });

        Optional<StaffTerminalCredential> found =
                credentials.lockByRestaurantIdAndStaffUserId(tenant.value(), actor.userId());
        if (found.isEmpty()) {
            // No code set costs the same verification as a wrong one, so the two answers are also the same time.
            accounts.spendDecoyVerification(code);
            LOG.info("Terminal unlock refused: this member has no terminal code memberId={}", actor.userId());
            throw invalidCode();
        }
        StaffTerminalCredential credential = found.get();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Optional<Duration> blocked = throttle.blockedFor(credential, now);
        if (blocked.isPresent()) {
            LOG.info("Terminal unlock throttled memberId={}", actor.userId());
            throw new TooManyRequestsException(LOCKED_OUT, blocked.get().toSeconds() + 1);
        }

        if (!accounts.matchesTerminalCode(code, credential.getCodeDigest())) {
            int attempts = credential.getFailedAttempts() + 1;
            Optional<Instant> lockedUntil = throttle.recordFailure(credential, now);
            credentials.saveAndFlush(credential);
            if (lockedUntil.isPresent()) {
                audit.record(AuditEvent.TERMINAL_LOCKED_OUT, actor.userId(), member.getDisplayName(),
                        AuditDetails.of(AuditEvent.TERMINAL_LOCKED_OUT)
                                .number("failedAttempts", attempts)
                                .text("lockedUntil", lockedUntil.get().toString())
                                .build());
                LOG.warn("Terminal locked out memberId={} failedAttempts={}", actor.userId(), attempts);
                throw new TooManyRequestsException(LOCKED_OUT, TerminalUnlockThrottle.LOCKOUT.toSeconds() + 1);
            }
            LOG.info("Terminal unlock refused: wrong code memberId={}", actor.userId());
            throw invalidCode();
        }

        throttle.reset(credential, now);
        credentials.saveAndFlush(credential);
        if (audit.subjectOf(AuditEvent.TERMINAL_UNLOCKED, clientRequestId).isEmpty()) {
            audit.record(AuditEvent.TERMINAL_UNLOCKED, actor.userId(), member.getDisplayName(),
                    AuditDetails.of(AuditEvent.TERMINAL_UNLOCKED).build(), clientRequestId, null);
        }
        LOG.info("Terminal unlocked memberId={}", actor.userId());
        // The roles are the account's own, which StaffAccountStateFilter has already checked against the token
        // this request carried, so the answer cannot name a role the session did not already hold.
        return new StaffProfile(member.getId(), tenant.value(), member.getEmail(), member.getDisplayName(),
                sortedRoles(member));
    }

    /** Whether a member has an active terminal code, and nothing about what it is. */
    @Transactional(readOnly = true)
    public CredentialState state(TenantId tenant, UUID staffId) {
        StaffTerminalCredential credential = credentials
                .findByRestaurantIdAndStaffUserId(tenant.value(), staffId)
                .orElseThrow(TerminalUnlockService::memberNotFound);
        return new CredentialState(credential.getStaffUserId(), credential.getSetAt(),
                credential.getSetBy().equals(credential.getStaffUserId()), credential.getLockedUntil());
    }

    private static List<String> sortedRoles(StaffUser member) {
        return List.of(member.getRoles()).stream().sorted().toList();
    }

    private static ApiProblemException invalidCode() {
        return new ApiProblemException(HttpStatus.UNAUTHORIZED, INVALID_CODE);
    }

    /** A member of another restaurant and an unknown id look exactly alike. */
    private static ApiProblemException memberNotFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, "The requested resource was not found.");
    }

    /**
     * That a member has an active terminal code.
     *
     * @param setBySelf true when the member chose their own code, false when a manager issued it, which is the
     *        fact a reviewer wants and the one the code itself can never answer
     */
    public record CredentialState(UUID staffId, Instant setAt, boolean setBySelf, Instant lockedUntil) {
    }
}
