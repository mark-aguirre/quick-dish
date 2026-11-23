package ph.quickdish.api.common.crypto;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The authenticated-but-not-encrypted context of a ciphertext: what the secret is for
 * ({@code purpose}), whose it is, and which payment environment it belongs to. Moving a
 * ciphertext to another row, restaurant, environment or field makes decryption fail.
 *
 * @param purpose     lowercase label such as {@code paymongo-secret-key}
 * @param restaurantId the owning restaurant
 * @param environment {@code TEST} or {@code LIVE}, or null when the secret has no environment
 */
public record AssociatedData(String purpose, UUID restaurantId, String environment) {

    private static final Pattern PURPOSE = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
    private static final Pattern ENVIRONMENT = Pattern.compile("[A-Z]{1,16}");
    private static final String VERSION_TAG = "qd-cred-v1";

    public AssociatedData {
        Objects.requireNonNull(purpose, "purpose");
        Objects.requireNonNull(restaurantId, "restaurantId");
        if (!PURPOSE.matcher(purpose).matches()) {
            throw new IllegalArgumentException("Purpose must be 1-64 lowercase letters, digits or hyphens");
        }
        if (environment != null && !ENVIRONMENT.matcher(environment).matches()) {
            throw new IllegalArgumentException("Environment must be 1-16 uppercase letters");
        }
    }

    public static AssociatedData of(String purpose, UUID restaurantId, String environment) {
        return new AssociatedData(purpose, restaurantId, environment);
    }

    /** The canonical byte form fed to GCM as additional authenticated data. */
    byte[] toBytes() {
        String canonical = String.join("|", VERSION_TAG, purpose, restaurantId.toString(),
                environment == null ? "-" : environment);
        return canonical.getBytes(StandardCharsets.UTF_8);
    }
}