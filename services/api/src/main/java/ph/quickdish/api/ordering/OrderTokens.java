package ph.quickdish.api.ordering;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.random.RandomGenerator;

/**
 * The order access token: 32 random bytes (256 bits) from a {@link SecureRandom}, written as 43 Base64URL characters
 * without padding. It is the customer's proof that they placed the order. The plaintext is never stored: the order
 * keeps its SHA-256 and a sealed copy ({@link OrderTokenSealer}) that only a repeated checkout request opens. The token
 * identifies nothing by itself.
 */
final class OrderTokens {

    static final int TOKEN_LENGTH = 43;
    private static final int TOKEN_BYTES = 32;

    private OrderTokens() {
    }

    static String generate(RandomGenerator random) {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** SHA-256 of the token text; the only form in which a token is stored or compared. */
    static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    /** True for exactly 43 URL-safe Base64 characters; anything else cannot be an issued token. */
    static boolean isWellFormed(String token) {
        if (token == null || token.length() != TOKEN_LENGTH) {
            return false;
        }
        for (int i = 0; i < TOKEN_LENGTH; i++) {
            char c = token.charAt(i);
            boolean urlSafe = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_';
            if (!urlSafe) {
                return false;
            }
        }
        return true;
    }
}
