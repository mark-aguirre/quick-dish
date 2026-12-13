package ph.quickdish.api.identity;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ph.quickdish.api.common.mail.EmailRequestedEvent;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.identity.StaffCredentialTokens.IssuedToken;
import ph.quickdish.api.tenant.RestaurantDirectory;

/**
 * The three things a person can do without a session: accept an invitation, ask for a password reset, and
 * complete one. Each resolves the restaurant from its slug first and then works only inside it, so a link can
 * never be matched against another tenant's member.
 *
 * <p><b>One refusal per purpose.</b> An unknown restaurant, a malformed token, an unknown token, an expired,
 * consumed or revoked one, a token issued for the other purpose, and a member who may not use it all answer the
 * same 401. A caller therefore learns nothing about which restaurants or accounts exist, and the log records the
 * reason as a fixed name with no token, digest or email address beside it.
 *
 * <p><b>Nothing here signs anyone in.</b> Both completions answer 204 and the console sends the person to the
 * sign-in page, so the most sensitive response in the API is never issued on a route anyone can post a token to.
 */
@Service
public class StaffCredentialService {

    /** Mailbox protection an attacker cannot dodge by changing address: resets per account per hour. */
    static final int MAX_RESETS_PER_HOUR = 3;
    static final String INVALID_INVITATION =
            "This invitation link is invalid or has expired. Ask an administrator to send a new one.";
    static final String INVALID_RESET = "This reset link is invalid or has expired. Ask for a new one.";
    static final String INVITATION_CODE = "staff-invitation-invalid";
    static final String RESET_CODE = "staff-reset-invalid";

    private static final Logger LOG = LoggerFactory.getLogger(StaffCredentialService.class);
    private static final Duration MAIL_WINDOW = Duration.ofHours(1);

    /** Why a credential link was refused. Logged as a name; never beside a token, digest or address. */
    private enum Refusal {
        UNKNOWN_RESTAURANT,
        MALFORMED_TOKEN,
        UNKNOWN_TOKEN,
        TOKEN_SETTLED_OR_EXPIRED,
        MEMBER_MAY_NOT_USE_IT
    }

    private final StaffUserRepository users;
    private final StaffCredentialTokenRepository credentialTokens;
    private final StaffRefreshTokenRepository refreshTokens;
    private final StaffChangeEventRepository changes;
    private final StaffCredentialTokens tokens;
    private final StaffAccountService accounts;
    private final StaffEmails emails;
    private final RestaurantDirectory restaurants;
    private final PasswordResetThrottle throttle;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transactions;
    private final Clock clock;

    StaffCredentialService(StaffUserRepository users, StaffCredentialTokenRepository credentialTokens,
            StaffRefreshTokenRepository refreshTokens, StaffChangeEventRepository changes,
            StaffCredentialTokens tokens, StaffAccountService accounts, StaffEmails emails,
            RestaurantDirectory restaurants, PasswordResetThrottle throttle, ApplicationEventPublisher events,
            TransactionTemplate transactions, Clock clock) {
        this.users = users;
        this.credentialTokens = credentialTokens;
        this.refreshTokens = refreshTokens;
        this.changes = changes;
        this.tokens = tokens;
        this.accounts = accounts;
        this.emails = emails;
        this.restaurants = restaurants;
        this.throttle = throttle;
        this.events = events;
        this.transactions = transactions;
        this.clock = clock;
    }

    /**
     * Sets the password of an invited member and activates the account.
     *
     * @throws ApiProblemException 400 when the password does not meet the policy, with the token left unconsumed
     *         so the link still works; 401 {@code staff-invitation-invalid} for every unusable link
     */
    public void acceptInvitation(String restaurantSlug, String token, String password) {
        requirePolicyPassword(password);
        consume(restaurantSlug, token, password, StaffCredentialPurpose.INVITE);
    }

    /**
     * Sets a new password from a reset link and revokes every session of that account, so anyone signed in with
     * the old password is signed out.
     *
     * @throws ApiProblemException 400 when the password does not meet the policy; 401 {@code staff-reset-invalid}
     *         for every unusable link
     */
    public void confirmPasswordReset(String restaurantSlug, String token, String password) {
        requirePolicyPassword(password);
        consume(restaurantSlug, token, password, StaffCredentialPurpose.PASSWORD_RESET);
    }

    /**
     * Mails a reset link, if there is an account to mail one to. It does its work after the caller has already
     * been promised a 202, because the answer must be identical for an existing account, a deactivated one, a
     * wrong email and a wrong restaurant: this endpoint is the only one an anonymous caller can aim at a chosen
     * address.
     *
     * @param clientIp the trusted client address; part of the throttle key
     * @throws ph.quickdish.api.common.web.TooManyRequestsException when this address, restaurant and email have
     *         used up their hour
     */
    public void requestPasswordReset(String restaurantSlug, String email, String clientIp) {
        String slug = restaurants.normalizeSlug(restaurantSlug);
        String normalizedEmail = StaffUser.normalizeEmail(email);
        throttle.checkAndRecord(clientIp, slug, normalizedEmail);

        Optional<TenantId> tenant = restaurants.findActiveTenantBySlug(slug);
        if (tenant.isEmpty()) {
            LOG.info("Password reset requested for an unknown restaurant");
            return;
        }
        transactions.executeWithoutResult(status -> issueSelfServiceReset(tenant.get(), normalizedEmail));
    }

    private void issueSelfServiceReset(TenantId tenant, String normalizedEmail) {
        Optional<StaffUser> found = users.findByRestaurantIdAndEmail(tenant.value(), normalizedEmail);
        if (found.isEmpty()) {
            LOG.info("Password reset requested for an address that is not on this team");
            return;
        }
        StaffUser member = found.get();
        if (member.getStatus() == StaffMemberStatus.DEACTIVATED) {
            // Their access was removed on purpose; a reset link would hand it back.
            LOG.info("Password reset not sent: the account is deactivated memberId={}", member.getId());
            return;
        }
        long recent = credentialTokens.countRecentByRestaurantIdAndUserId(tenant.value(), member.getId(),
                StaffCredentialPurpose.PASSWORD_RESET, clock.instant().minus(MAIL_WINDOW));
        if (recent >= MAX_RESETS_PER_HOUR) {
            LOG.info("Password reset not sent: the per-account hourly cap is reached memberId={}", member.getId());
            return;
        }
        IssuedToken token = tokens.issue(tenant, member.getId(), StaffCredentialPurpose.PASSWORD_RESET, null);
        changes.save(StaffChangeEvent.bySelf(tenant, member.getId(),
                StaffChangeAction.PASSWORD_RESET_REQUESTED));
        RestaurantDirectory.RestaurantIdentity restaurant = restaurants.findActiveIdentity(tenant).orElseThrow();
        events.publishEvent(new EmailRequestedEvent(emails.passwordReset(member.getEmail(),
                member.getDisplayName(), restaurant.name(), restaurant.slug(), token.token(),
                token.expiresAt())));
        LOG.info("Password reset link issued memberId={}", member.getId());
    }

    /**
     * Resolves the link, writes the password and settles the token in one transaction. Both flows are the same
     * work: the only differences are which statuses may use the link and which record is written.
     */
    private void consume(String restaurantSlug, String token, String password, StaffCredentialPurpose purpose) {
        Optional<TenantId> tenant = restaurants.findActiveTenantBySlug(restaurantSlug);
        if (tenant.isEmpty()) {
            throw refuse(purpose, Refusal.UNKNOWN_RESTAURANT);
        }
        if (!StaffCredentialTokens.wellFormed(token)) {
            throw refuse(purpose, Refusal.MALFORMED_TOKEN);
        }
        byte[] hash = StaffCredentialTokens.digest(token);
        Refusal refusal = transactions.execute(status -> apply(tenant.get(), hash, password, purpose));
        if (refusal != null) {
            throw refuse(purpose, refusal);
        }
    }

    /** @return null when the password was set, or why the link was refused */
    private Refusal apply(TenantId tenant, byte[] hash, String password, StaffCredentialPurpose purpose) {
        Instant now = clock.instant();
        Optional<StaffCredentialToken> found =
                credentialTokens.findByRestaurantIdAndTokenHashAndPurpose(tenant.value(), hash, purpose);
        if (found.isEmpty()) {
            return Refusal.UNKNOWN_TOKEN;
        }
        StaffCredentialToken credential = found.get();
        // The row is write-locked, so a second use of one link sees this one's consumedAt and is refused.
        if (!credential.isUsable(now)) {
            return Refusal.TOKEN_SETTLED_OR_EXPIRED;
        }
        Optional<StaffUser> foundMember =
                users.findByIdAndRestaurantId(credential.getUserId(), tenant.value());
        if (foundMember.isEmpty() || !mayUse(foundMember.get(), purpose)) {
            return Refusal.MEMBER_MAY_NOT_USE_IT;
        }
        StaffUser member = foundMember.get();

        member.setPassword(accounts.hash(password));
        users.save(member);
        credential.markConsumed(now);
        credentialTokens.save(credential);
        // Any other live link of this member is now stale: the password it would have set is already set.
        credentialTokens.revokeAllLiveByRestaurantIdAndUserId(tenant.value(), member.getId(), now);
        // No session may pre-date the password the person just chose.
        int sessions = refreshTokens.revokeByRestaurantIdAndUserId(tenant.value(), member.getId(), now);
        changes.save(StaffChangeEvent.bySelf(tenant, member.getId(), purpose == StaffCredentialPurpose.INVITE
                ? StaffChangeAction.INVITE_ACCEPTED : StaffChangeAction.PASSWORD_RESET_COMPLETED));
        events.publishEvent(new StaffAccessRevokedEvent(tenant, member.getId()));
        LOG.info("Staff password set from a {} link memberId={} sessionsRevoked={}", purpose, member.getId(),
                sessions);
        return null;
    }

    /** An invitation is only for someone still waiting; a reset also serves an invited member, never a removed one. */
    private static boolean mayUse(StaffUser member, StaffCredentialPurpose purpose) {
        return purpose == StaffCredentialPurpose.INVITE
                ? member.getStatus() == StaffMemberStatus.INVITED
                : member.getStatus() != StaffMemberStatus.DEACTIVATED;
    }

    /**
     * Checks the chosen password against the policy before the link is touched, so a password that is too short
     * leaves the link usable. The message never quotes the value.
     */
    private static void requirePolicyPassword(String password) {
        try {
            StaffAccountService.requireAcceptable(password);
        } catch (IllegalArgumentException e) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "Use a password of at least 12 characters.");
        }
    }

    private static ApiProblemException refuse(StaffCredentialPurpose purpose, Refusal refusal) {
        LOG.info("Credential link refused purpose={} reason={}", purpose, refusal);
        return new ApiProblemException(HttpStatus.UNAUTHORIZED,
                purpose == StaffCredentialPurpose.INVITE ? INVALID_INVITATION : INVALID_RESET,
                purpose == StaffCredentialPurpose.INVITE ? INVITATION_CODE : RESET_CODE);
    }
}
