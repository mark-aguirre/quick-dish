package ph.quickdish.api.tab;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.random.RandomGenerator;

/**
 * The tab access token: 24 random bytes (192 bits) from a {@link SecureRandom}, written as 32 Base64URL characters
 * without padding. It is the capability that reads and settles one tab, exactly as the order access token guards
 * order status, and it is minted from the same physical-presence proof: a valid scene token for a chair of that
 * table.
 *
 * <p>The plaintext is never stored. The tab keeps its SHA-256, which is the only form a lookup ever compares, and a
 * sealed copy ({@link TabTokenSealer}) so that a repeated open-or-join can return the same token. The token
 * identifies nothing by itself, is never logged and is never a URL part.
 */
final class TabTokens {

    static final int TOKEN_LENGTH = 32;
    private static final int TOKEN_BYTES = 24;

    private TabTokens() {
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

    /** True for exactly 32 URL-safe Base64 characters; anything else cannot be an issued token. */
    static boolean isWellFormed(String token) {
        if (token == null || token.length() != TOKEN_LENGTH) {
            return false;
        }
        for (int index = 0; index < TOKEN_LENGTH; index++) {
            char character = token.charAt(index);
            boolean urlSafe = (character >= 'A' && character <= 'Z') || (character >= 'a' && character <= 'z')
                    || (character >= '0' && character <= '9') || character == '-' || character == '_';
            if (!urlSafe) {
                return false;
            }
        }
        return true;
    }
}
