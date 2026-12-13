package ph.quickdish.api.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Issues and consumes the single-use links behind invitations and password resets.
 *
 * <p>A link is 32 bytes from {@link SecureRandom} as unpadded Base64url, which is the same design the refresh
 * tokens use. Only its SHA-256 digest is stored: 256 bits of entropy makes guessing hopeless, so hashing the
 * token with Argon2id would buy nothing and cost a verification on every presented link.
 *
 * <p>Issuing revokes the member's previous live link of the same purpose in the same transaction, so a resend
 * really does stop the older mail from working; the partial unique index in the database then states that rule
 * rather than hoping for it.
 */
@Component
public class StaffCredentialTokens {

    /** 32 random bytes as unpadded Base64url. Checked before any database work. */
    static final Pattern TOKEN_FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final int TOKEN_BYTES = 32;
    private static final Duration MIN_INVITE_TTL = Duration.ofHours(1);
    private static final Duration MAX_TTL = Duration.ofDays(30);
    private static final Duration MIN_RESET_TTL = Duration.ofMinutes(5);
    private static final Duration MAX_RESET_TTL = Duration.ofHours(24);

    private final StaffCredentialTokenRepository tokens;
    private final Clock clock;
    private final Duration inviteTtl;
    private final Duration passwordResetTtl;
    private final SecureRandom random = new SecureRandom();

    StaffCredentialTokens(StaffCredentialTokenRepository tokens, Clock clock,
            @Value("${quickdish.security.invite.ttl:P7D}") Duration inviteTtl,
            @Value("${quickdish.security.password-reset.ttl:PT1H}") Duration passwordResetTtl) {
        this.tokens = tokens;
        this.clock = clock;
        this.inviteTtl = requireWithin(inviteTtl, MIN_INVITE_TTL, MAX_TTL, "quickdish.security.invite.ttl",
                "1 hour and 30 days");
        this.passwordResetTtl = requireWithin(passwordResetTtl, MIN_RESET_TTL, MAX_RESET_TTL,
                "quickdish.security.password-reset.ttl", "5 minutes and 24 hours");
    }

    /**
     * One issued link: the plaintext token for the mail and when it stops working. The plaintext exists here and
     * in the message body, and nowhere else.
     */
    public record IssuedToken(String token, Instant expiresAt) {
    }

    /**
     * Revokes the member's previous live link of this purpose and issues a new one. Runs in the caller's
     * transaction, so the revocation and the new link commit together.
     *
     * @param createdBy the administrator who asked, or null when the member asked for it themselves
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public IssuedToken issue(TenantId tenant, UUID userId, StaffCredentialPurpose purpose, UUID createdBy) {
        Instant now = clock.instant();
        tokens.revokeLiveByRestaurantIdAndUserId(tenant.value(), userId, purpose, now);
        String token = newToken();
        StaffCredentialToken issued = tokens.save(StaffCredentialToken.issue(tenant, userId, purpose,
                digest(token), createdBy, now, ttlOf(purpose)));
        return new IssuedToken(token, issued.getExpiresAt());
    }

    /** How long a link of this purpose lives. */
    public Duration ttlOf(StaffCredentialPurpose purpose) {
        return purpose == StaffCredentialPurpose.INVITE ? inviteTtl : passwordResetTtl;
    }

    /** True when the presented text could be one of our tokens, checked before any database work. */
    public static boolean wellFormed(String token) {
        return token != null && TOKEN_FORMAT.matcher(token).matches();
    }

    /** The SHA-256 digest a token is stored and looked up as. */
    public static byte[] digest(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static Duration requireWithin(Duration value, Duration min, Duration max, String property,
            String range) {
        if (value == null || value.compareTo(min) < 0 || value.compareTo(max) > 0) {
            throw new IllegalStateException(property + " must be between " + range);
        }
        return value;
    }
}
