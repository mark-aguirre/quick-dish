package ph.quickdish.api.identity;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.mail.EmailRequestedEvent;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.common.web.TooManyRequestsException;
import ph.quickdish.api.identity.StaffCredentialTokens.IssuedToken;
import ph.quickdish.api.identity.StaffDirectoryRequests.InviteRequest;
import ph.quickdish.api.identity.StaffDirectoryViews.StaffMemberPageView;
import ph.quickdish.api.identity.StaffDirectoryViews.StaffMemberView;
import ph.quickdish.api.tenant.RestaurantDirectory;

/**
 * A restaurant's own team, managed by its administrators. Every operation works on the tenant bound to the
 * current request and nothing else, so one restaurant can never read or change another's staff.
 *
 * <p>Two rules protect a restaurant from locking itself out, and both are enforced here rather than in the
 * database, because they span rows and need to know who is calling:
 * <ul>
 *   <li>nobody may demote or deactivate their own account — the fix is to ask a colleague, which is simpler to
 *       explain than a recovery that needs a QuickDish operator;</li>
 *   <li>the last active administrator may not be demoted or deactivated.</li>
 * </ul>
 * Every mutation first takes a transaction-scoped advisory lock on {@code (restaurant, "staff")}, so two
 * administrators demoting each other at the same moment cannot each count two active administrators and both
 * succeed. The lock is on a staff-specific key rather than the restaurant row, so staff administration never
 * blocks the ordering path.
 *
 * <p>A change takes effect on the member's next request, not when their fifteen-minute access token expires: the
 * member's sessions and credential links are revoked here, and {@link StaffAccessRevokedEvent} closes their live
 * kitchen streams after the commit.
 */
@Service
// Changing anyone's access is the owner's alone (D5): a manager who could grant roles could grant themselves
// ADMIN. It is the class default so a method added later fails closed; the two reads say otherwise for themselves.
@PreAuthorize("hasAuthority('PERM_STAFF_WRITE')")
public class StaffDirectoryService {

    static final int MAX_PAGE_SIZE = 100;
    static final int DEFAULT_PAGE_SIZE = 20;
    /** Mailbox protection: how many invitation mails one member may receive in an hour. */
    static final int MAX_INVITES_PER_HOUR = 5;
    /** Mailbox protection: how many reset mails one account may receive in an hour, whoever asks. */
    static final int MAX_RESETS_PER_HOUR = 3;

    private static final Logger LOG = LoggerFactory.getLogger(StaffDirectoryService.class);
    private static final String NOT_FOUND_DETAIL = "The requested resource was not found.";
    private static final String EMAIL_TAKEN_DETAIL = "Someone with that email is already on your team.";
    private static final String EMAIL_TAKEN_DEACTIVATED_DETAIL =
            "That email belongs to a deactivated account. Reactivate it instead.";
    private static final String LAST_ADMIN_DETAIL = "Your restaurant needs at least one active administrator.";
    private static final String SELF_CHANGE_DETAIL =
            "You can't change your own access. Ask another administrator.";
    private static final String INVITE_NOT_PENDING_DETAIL = "That person has already set their password.";
    private static final String DEACTIVATED_INVITE_DETAIL =
            "Reactivate this person before you invite them again.";
    private static final String DEACTIVATED_RESET_DETAIL =
            "Reactivate this person before you send them a reset link.";
    private static final String DEMO_ROLE_DETAIL = "DEMO is not a role you can assign.";
    private static final String INVITE_RATE_DETAIL =
            "You've sent several invites to this person recently. Try again later.";
    private static final String RESET_RATE_DETAIL =
            "You've sent several reset links to this person recently. Try again later.";
    private static final Duration MAIL_WINDOW = Duration.ofHours(1);
    private static final long MAIL_RETRY_AFTER_SECONDS = MAIL_WINDOW.toSeconds();

    private final StaffUserRepository users;
    private final StaffCredentialTokenRepository credentialTokens;
    private final StaffRefreshTokenRepository refreshTokens;
    private final StaffChangeEventRepository changes;
    private final StaffCredentialTokens tokens;
    private final StaffEmails emails;
    private final RestaurantDirectory restaurants;
    private final ApplicationEventPublisher events;
    private final JdbcClient jdbc;
    private final Clock clock;

    StaffDirectoryService(StaffUserRepository users, StaffCredentialTokenRepository credentialTokens,
            StaffRefreshTokenRepository refreshTokens, StaffChangeEventRepository changes,
            StaffCredentialTokens tokens, StaffEmails emails, RestaurantDirectory restaurants,
            ApplicationEventPublisher events, JdbcClient jdbc, Clock clock) {
        this.users = users;
        this.credentialTokens = credentialTokens;
        this.refreshTokens = refreshTokens;
        this.changes = changes;
        this.tokens = tokens;
        this.emails = emails;
        this.restaurants = restaurants;
        this.events = events;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * One page of the restaurant's team.
     *
     * @throws ApiProblemException 400 when the page or size is outside its bounds
     */
    @Transactional(readOnly = true)
    @PreAuthorize("hasAuthority('PERM_STAFF_READ')")
    public StaffMemberPageView list(Integer page, Integer size) {
        TenantId tenant = TenantContext.requireTenantId();
        int pageNumber = page == null ? 0 : page;
        int pageSize = size == null ? DEFAULT_PAGE_SIZE : size;
        if (pageNumber < 0 || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw invalid("page must be 0 or more and size between 1 and " + MAX_PAGE_SIZE + ".");
        }
        List<StaffUser> members =
                users.findPageByRestaurantId(tenant.value(), pageSize, (long) pageNumber * pageSize);
        long total = users.countByRestaurantId(tenant.value());
        int totalPages = (int) ((total + pageSize - 1) / pageSize);
        Map<UUID, Instant> expiries = pendingInviteExpiries(tenant, members);
        List<StaffMemberView> views = new ArrayList<>(members.size());
        for (StaffUser member : members) {
            views.add(view(member, expiries.get(member.getId())));
        }
        return new StaffMemberPageView(views, pageNumber, pageSize, total, totalPages);
    }

    /** @throws ApiProblemException 404 when the restaurant has no such member */
    @Transactional(readOnly = true)
    @PreAuthorize("hasAuthority('PERM_STAFF_READ')")
    public StaffMemberView get(UUID staffId) {
        TenantId tenant = TenantContext.requireTenantId();
        StaffUser member = require(tenant, staffId);
        return view(member, pendingInviteExpiry(tenant, member));
    }

    /**
     * Adds a person to the team as invited and asks for an invitation mail. The mail is a consequence of the
     * member existing, not a separate resource, so an SMTP outage leaves a member who can be invited again rather
     * than a failed call whose effect the administrator has to guess.
     *
     * @throws ApiProblemException 400 for an unusable email or name; 409 {@code staff-email-taken} when the
     *         address is already on this team
     */
    @Transactional
    public StaffMemberView invite(InviteRequest request) {
        Objects.requireNonNull(request, "request");
        requireAssignableRoles(request.roles());
        TenantId tenant = TenantContext.requireTenantId();
        lockStaff(tenant);
        CurrentStaff actor = CurrentStaff.current();

        String email = normalizedEmail(request.email());
        users.findByRestaurantIdAndEmail(tenant.value(), email).ifPresent(existing -> {
            LOG.info("Staff invite refused: the email is already on this team");
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    existing.getStatus() == StaffMemberStatus.DEACTIVATED
                            ? EMAIL_TAKEN_DEACTIVATED_DETAIL : EMAIL_TAKEN_DETAIL, "staff-email-taken");
        });

        StaffUser member;
        try {
            member = users.save(StaffUser.invite(tenant, email, request.displayName(), roleNames(request.roles())));
        } catch (IllegalArgumentException e) {
            throw invalid("Enter a valid email address and a name of 1 to 120 characters.");
        }
        IssuedToken token = tokens.issue(tenant, member.getId(), StaffCredentialPurpose.INVITE, actor.userId());
        changes.save(StaffChangeEvent.by(tenant, actor.userId(), member.getId(), StaffChangeAction.INVITED));
        publishInvitation(tenant, member, token);
        LOG.info("Staff invited memberId={} roles={} actor={}", member.getId(), member.getRoles(), actor.userId());
        return view(member, token.expiresAt());
    }

    /**
     * Issues a fresh invitation link and asks for a new mail. The previous link stops working, which is the whole
     * point of a resend.
     *
     * @throws ApiProblemException 404 when there is no such member; 409 when they already set a password or are
     *         deactivated; 429 when this member has already received several invitations this hour
     */
    @Transactional
    public StaffMemberView resendInvitation(UUID staffId) {
        TenantId tenant = TenantContext.requireTenantId();
        lockStaff(tenant);
        CurrentStaff actor = CurrentStaff.current();
        StaffUser member = require(tenant, staffId);
        if (member.getStatus() == StaffMemberStatus.DEACTIVATED) {
            throw conflict(DEACTIVATED_INVITE_DETAIL, "staff-member-deactivated");
        }
        if (member.getStatus() != StaffMemberStatus.INVITED) {
            throw conflict(INVITE_NOT_PENDING_DETAIL, "staff-invite-not-pending");
        }
        requireMailBudget(tenant, member.getId(), StaffCredentialPurpose.INVITE, MAX_INVITES_PER_HOUR,
                INVITE_RATE_DETAIL);

        IssuedToken token = tokens.issue(tenant, member.getId(), StaffCredentialPurpose.INVITE, actor.userId());
        changes.save(StaffChangeEvent.by(tenant, actor.userId(), member.getId(), StaffChangeAction.INVITE_RESENT));
        publishInvitation(tenant, member, token);
        LOG.info("Staff invitation resent memberId={} actor={}", member.getId(), actor.userId());
        return view(member, token.expiresAt());
    }

    /**
     * Replaces one member's roles.
     *
     * @throws ApiProblemException 404 when there is no such member; 409 {@code staff-self-change} when the caller
     *         is the subject and would lose their own administrator role, or {@code staff-last-admin} when the
     *         restaurant would be left with no active administrator
     */
    @Transactional
    public StaffMemberView setRoles(UUID staffId, Set<StaffRole> roles) {
        requireAssignableRoles(roles);
        TenantId tenant = TenantContext.requireTenantId();
        lockStaff(tenant);
        CurrentStaff actor = CurrentStaff.current();
        StaffUser member = require(tenant, staffId);
        if (roles == null || roles.isEmpty()) {
            throw invalid("Choose at least one role.");
        }
        String[] previous = member.getRoles();
        String[] next = roleNames(roles);
        if (sameRoles(previous, next)) {
            return view(member, pendingInviteExpiry(tenant, member));
        }
        boolean losesAdmin = contains(previous, StaffRole.ADMIN) && !roles.contains(StaffRole.ADMIN);
        if (losesAdmin) {
            requireNotSelf(actor, member);
            requireAnotherActiveAdminRemains(tenant, member);
        }
        member.replaceRoles(next);
        users.save(member);
        changes.save(StaffChangeEvent.roleChange(tenant, actor.userId(), member.getId(), previous, next));
        endSessions(tenant, member);
        LOG.info("Staff roles changed memberId={} from={} to={} actor={}", member.getId(), previous, next,
                actor.userId());
        return view(member, pendingInviteExpiry(tenant, member));
    }

    /**
     * Removes a member's access, and with it any pending invitation: the member's sessions and credential links
     * are revoked here and their live streams are closed after the commit, so the removal holds on their very next
     * request. Idempotent.
     *
     * @throws ApiProblemException 404 when there is no such member; 409 for a self-change or the last active
     *         administrator
     */
    @Transactional
    public StaffMemberView deactivate(UUID staffId) {
        TenantId tenant = TenantContext.requireTenantId();
        lockStaff(tenant);
        CurrentStaff actor = CurrentStaff.current();
        StaffUser member = require(tenant, staffId);
        if (member.getStatus() == StaffMemberStatus.DEACTIVATED) {
            return view(member, null);
        }
        requireNotSelf(actor, member);
        if (contains(member.getRoles(), StaffRole.ADMIN)) {
            requireAnotherActiveAdminRemains(tenant, member);
        }
        member.deactivate();
        users.save(member);
        credentialTokens.revokeAllLiveByRestaurantIdAndUserId(tenant.value(), member.getId(), clock.instant());
        changes.save(StaffChangeEvent.by(tenant, actor.userId(), member.getId(), StaffChangeAction.DEACTIVATED));
        int sessions = endSessions(tenant, member);
        LOG.info("Staff deactivated memberId={} actor={} sessionsRevoked={}", member.getId(), actor.userId(),
                sessions);
        return view(member, null);
    }

    /**
     * Gives access back. A member who had a password returns to active with that password still valid; one who
     * never set a password returns to invited with a fresh link, because there is no credential to return them to.
     * Idempotent.
     *
     * @throws ApiProblemException 404 when there is no such member
     */
    @Transactional
    public StaffMemberView reactivate(UUID staffId) {
        TenantId tenant = TenantContext.requireTenantId();
        lockStaff(tenant);
        CurrentStaff actor = CurrentStaff.current();
        StaffUser member = require(tenant, staffId);
        if (member.getStatus() != StaffMemberStatus.DEACTIVATED) {
            return view(member, pendingInviteExpiry(tenant, member));
        }
        StaffMemberStatus restored = member.reactivate();
        users.save(member);
        changes.save(StaffChangeEvent.by(tenant, actor.userId(), member.getId(), StaffChangeAction.REACTIVATED));
        Instant inviteExpiresAt = null;
        if (restored == StaffMemberStatus.INVITED) {
            IssuedToken token = tokens.issue(tenant, member.getId(), StaffCredentialPurpose.INVITE, actor.userId());
            publishInvitation(tenant, member, token);
            inviteExpiresAt = token.expiresAt();
        }
        LOG.info("Staff reactivated memberId={} status={} actor={}", member.getId(), restored, actor.userId());
        return view(member, inviteExpiresAt);
    }

    /**
     * Mails a member a reset link. It deliberately does not end their current sessions, so an administrator
     * cannot use this route to sign a colleague out; only completing the reset does that.
     *
     * @throws ApiProblemException 404 when there is no such member; 409 when they are deactivated; 429 when this
     *         account has already received several reset links this hour
     */
    @Transactional
    public StaffMemberView sendPasswordReset(UUID staffId) {
        TenantId tenant = TenantContext.requireTenantId();
        lockStaff(tenant);
        CurrentStaff actor = CurrentStaff.current();
        StaffUser member = require(tenant, staffId);
        if (member.getStatus() == StaffMemberStatus.DEACTIVATED) {
            throw conflict(DEACTIVATED_RESET_DETAIL, "staff-member-deactivated");
        }
        requireMailBudget(tenant, member.getId(), StaffCredentialPurpose.PASSWORD_RESET, MAX_RESETS_PER_HOUR,
                RESET_RATE_DETAIL);

        IssuedToken token = tokens.issue(tenant, member.getId(), StaffCredentialPurpose.PASSWORD_RESET,
                actor.userId());
        changes.save(StaffChangeEvent.by(tenant, actor.userId(), member.getId(),
                StaffChangeAction.PASSWORD_RESET_SENT));
        publishPasswordReset(tenant, member, token);
        LOG.info("Staff password reset sent memberId={} actor={}", member.getId(), actor.userId());
        return view(member, pendingInviteExpiry(tenant, member));
    }

    // ------------------------------------------------------------------------------------------ shared helpers

    /** Serializes every staff change of one restaurant until the transaction ends. */
    private void lockStaff(TenantId tenant) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:lockKey, 0))")
                .param("lockKey", "staff:" + tenant.value())
                .query().listOfRows();
    }

    private StaffUser require(TenantId tenant, UUID staffId) {
        return users.findByIdAndRestaurantId(staffId, tenant.value()).orElseThrow(() -> {
            LOG.debug("Staff member not found in this restaurant");
            return new ApiProblemException(HttpStatus.NOT_FOUND, NOT_FOUND_DETAIL);
        });
    }

    /**
     * Refuses a role a restaurant may not grant. Only {@code DEMO} is such a role, and the check has to live here
     * rather than in the request record: Jackson binds {@code "DEMO"} the moment the enum has it, so without this
     * any administrator could mint a read-everything account in a live tenant, or append {@code DEMO} to a real
     * administrator and silently disable every write that person makes.
     */
    private static void requireAssignableRoles(Set<StaffRole> roles) {
        if (roles == null) {
            return;
        }
        for (StaffRole role : roles) {
            if (!role.isAssignableByATenant()) {
                LOG.info("Staff role change refused: {} is not an assignable role", role);
                throw invalid(DEMO_ROLE_DETAIL);
            }
        }
    }

    private static void requireNotSelf(CurrentStaff actor, StaffUser member) {
        if (actor.userId().equals(member.getId())) {
            LOG.info("Staff change refused: an administrator tried to change their own access");
            throw conflict(SELF_CHANGE_DETAIL, "staff-self-change");
        }
    }

    /** The subject currently counts as an active administrator, so another one has to remain. */
    private void requireAnotherActiveAdminRemains(TenantId tenant, StaffUser member) {
        if (member.getStatus() != StaffMemberStatus.ACTIVE) {
            return;
        }
        if (users.countActiveAdminsByRestaurantId(tenant.value()) <= 1) {
            LOG.info("Staff change refused: it would leave the restaurant with no active administrator");
            throw conflict(LAST_ADMIN_DETAIL, "staff-last-admin");
        }
    }

    private void requireMailBudget(TenantId tenant, UUID userId, StaffCredentialPurpose purpose, int maximum,
            String detail) {
        long recent = credentialTokens.countRecentByRestaurantIdAndUserId(tenant.value(), userId, purpose,
                clock.instant().minus(MAIL_WINDOW));
        if (recent >= maximum) {
            LOG.info("Staff credential mail refused by the per-account cap purpose={} memberId={}", purpose,
                    userId);
            throw new TooManyRequestsException(detail, MAIL_RETRY_AFTER_SECONDS);
        }
    }

    /** Revokes every session of the member and asks the kitchen to close their streams once this commits. */
    private int endSessions(TenantId tenant, StaffUser member) {
        int revoked = refreshTokens.revokeByRestaurantIdAndUserId(tenant.value(), member.getId(), clock.instant());
        events.publishEvent(new StaffAccessRevokedEvent(tenant, member.getId()));
        return revoked;
    }

    private void publishInvitation(TenantId tenant, StaffUser member, IssuedToken token) {
        RestaurantDirectory.RestaurantIdentity restaurant = requireRestaurant(tenant);
        events.publishEvent(new EmailRequestedEvent(emails.invitation(member.getEmail(), member.getDisplayName(),
                restaurant.name(), restaurant.slug(), token.token(), token.expiresAt())));
    }

    private void publishPasswordReset(TenantId tenant, StaffUser member, IssuedToken token) {
        RestaurantDirectory.RestaurantIdentity restaurant = requireRestaurant(tenant);
        events.publishEvent(new EmailRequestedEvent(emails.passwordReset(member.getEmail(),
                member.getDisplayName(), restaurant.name(), restaurant.slug(), token.token(),
                token.expiresAt())));
    }

    private RestaurantDirectory.RestaurantIdentity requireRestaurant(TenantId tenant) {
        return restaurants.findActiveIdentity(tenant).orElseThrow(() -> {
            LOG.warn("Staff change requested for a restaurant that is gone or inactive");
            return new ApiProblemException(HttpStatus.NOT_FOUND, NOT_FOUND_DETAIL);
        });
    }

    private Map<UUID, Instant> pendingInviteExpiries(TenantId tenant, List<StaffUser> members) {
        List<UUID> waiting = members.stream()
                .filter(member -> member.getStatus() == StaffMemberStatus.INVITED)
                .map(StaffUser::getId)
                .toList();
        if (waiting.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Instant> expiries = new HashMap<>();
        for (Object[] row : credentialTokens.findLiveExpiryByRestaurantIdAndUserIds(tenant.value(), waiting,
                StaffCredentialPurpose.INVITE, clock.instant())) {
            expiries.put((UUID) row[0], (Instant) row[1]);
        }
        return expiries;
    }

    private Instant pendingInviteExpiry(TenantId tenant, StaffUser member) {
        return member.getStatus() == StaffMemberStatus.INVITED
                ? pendingInviteExpiries(tenant, List.of(member)).get(member.getId())
                : null;
    }

    private String normalizedEmail(String email) {
        try {
            return StaffUser.validatedEmail(email);
        } catch (IllegalArgumentException e) {
            throw invalid("Enter a valid email address.");
        }
    }

    private static String[] roleNames(Set<StaffRole> roles) {
        return roles.stream().map(StaffRole::name).sorted().toArray(String[]::new);
    }

    private static boolean contains(String[] roles, StaffRole role) {
        return Arrays.asList(roles).contains(role.name());
    }

    private static boolean sameRoles(String[] left, String[] right) {
        return Set.of(left).equals(Set.of(right));
    }

    private static StaffMemberView view(StaffUser member, Instant inviteExpiresAt) {
        return new StaffMemberView(member.getId(), member.getEmail(), member.getDisplayName(),
                Arrays.stream(member.getRoles()).sorted().toList(), member.getStatus(), inviteExpiresAt,
                member.getCreatedAt(), member.getUpdatedAt());
    }

    private static ApiProblemException invalid(String detail) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, detail);
    }

    private static ApiProblemException conflict(String detail, String code) {
        return new ApiProblemException(HttpStatus.CONFLICT, detail, code);
    }
}
