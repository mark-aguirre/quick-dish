package ph.quickdish.api.privacy;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Where the answer to a data-subject request is sent: an email address or a phone number, normalised, and the mask
 * the register shows instead of it.
 *
 * <p>The register itself creates personal data — answering a request requires knowing where to send the answer —
 * so the value is sealed with the same envelope the claim evidence uses and is read back only as a mask the server
 * derives. A mask is never accepted from a caller: a client that could send its own would be a client that could
 * make the register say anything.
 */
public final class RequesterContact {

    private static final int MIN_LENGTH = 3;
    private static final int MAX_LENGTH = 254;

    /** The same shape {@code staff_users.email} has carried since {@code V1}, loosened only to be a local check. */
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s.]+(\\.[^@\\s.]+)+");

    /** Seven to twenty digits, optionally led by a plus, with spaces, dashes and brackets allowed as written. */
    private static final Pattern PHONE_SHAPE = Pattern.compile("\\+?[0-9 ()-]{7,24}");

    private static final int PHONE_MIN_DIGITS = 7;
    private static final int PHONE_MAX_DIGITS = 20;

    /** How many trailing digits of a phone number the mask keeps, which is enough to recognise your own. */
    private static final int PHONE_TAIL = 2;

    private RequesterContact() {
    }

    /** A normalised contact and the mask stored beside its ciphertext. */
    public record Normalized(String value, String masked) {
    }

    /**
     * Normalises and checks one contact.
     *
     * @throws IllegalArgumentException when it is neither an email address nor a plain phone number. The value
     *         that failed is never part of the message and is never echoed back
     */
    public static Normalized of(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("requesterContact is required.");
        }
        String trimmed = raw.strip();
        if (trimmed.length() < MIN_LENGTH || trimmed.length() > MAX_LENGTH
                || trimmed.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(
                    "requesterContact must be 3 to 254 characters without control characters.");
        }
        if (trimmed.indexOf('@') >= 0) {
            String email = trimmed.toLowerCase(Locale.ROOT);
            if (!EMAIL.matcher(email).matches()) {
                throw new IllegalArgumentException("requesterContact must be a valid email address.");
            }
            return new Normalized(email, maskEmail(email));
        }
        String digits = trimmed.replaceAll("[^0-9]", "");
        if (!PHONE_SHAPE.matcher(trimmed).matches()
                || digits.length() < PHONE_MIN_DIGITS || digits.length() > PHONE_MAX_DIGITS) {
            throw new IllegalArgumentException(
                    "requesterContact must be an email address or a phone number of 7 to 20 digits.");
        }
        String phone = (trimmed.startsWith("+") ? "+" : "") + digits;
        return new Normalized(phone, maskPhone(phone, digits));
    }

    /** {@code juan@example.com} becomes {@code j***@example.com}: enough to recognise, not enough to reach. */
    private static String maskEmail(String email) {
        int at = email.indexOf('@');
        return email.charAt(0) + "***" + email.substring(at);
    }

    private static String maskPhone(String phone, String digits) {
        String lead = phone.startsWith("+") ? "+" : "";
        return lead + "*".repeat(digits.length() - PHONE_TAIL) + digits.substring(digits.length() - PHONE_TAIL);
    }
}
