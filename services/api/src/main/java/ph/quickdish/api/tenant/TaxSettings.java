package ph.quickdish.api.tenant;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One restaurant's tax identity, as the BIR Certificate of Registration (Form 2303) states it: whether it is
 * VAT-registered, the registered business name, the TIN, the business address, the branch code, and the permit and
 * invoice-series text a receipt prints verbatim.
 *
 * <p>The TIN is held digits-only, nine digits or twelve with the branch suffix, because one canonical form is what
 * the database can check and what makes {@code 123-456-789}, {@code 123456789} and {@code 123 456 789} the same
 * number. Rendering it back as {@code NNN-NNN-NNN} is a presentation decision, made once in
 * {@link #formattedTin()}. There is no check-digit rule: the BIR publishes no checksum for the 9+3 TIN, so
 * inventing one would reject valid numbers.
 */
public record TaxSettings(
        VatRegistration vatRegistration,
        String registeredName,
        String tin,
        String businessAddress,
        String branchCode,
        String birPermit,
        String invoiceSeries) {

    /** The written forms an administrator may type: separators are optional and may be dashes or spaces. */
    private static final Pattern WRITTEN_TIN = Pattern.compile("[0-9]{3}[- ]?[0-9]{3}[- ]?[0-9]{3}([- ]?[0-9]{3,5})?");
    private static final Pattern BRANCH_CODE = Pattern.compile("[0-9]{3,5}");
    private static final int NAME_MAX = 200;
    private static final int TEXT_MAX = 300;

    public TaxSettings {
        Objects.requireNonNull(vatRegistration, "vatRegistration");
    }

    /** The tax identity of a restaurant that has never opened the Tax and BIR card. */
    public static TaxSettings none() {
        return new TaxSettings(VatRegistration.VAT_REGISTERED, null, null, null, null, null, null);
    }

    /**
     * Normalizes and checks what an administrator typed: text is trimmed and blank becomes null, the TIN is reduced
     * to its digits, and every bound of section 7.3 is enforced here rather than at each caller.
     *
     * @throws IllegalArgumentException with a message naming the field, never echoing the value
     */
    public static TaxSettings of(VatRegistration vatRegistration, String registeredName, String tin,
            String businessAddress, String branchCode, String birPermit, String invoiceSeries) {
        if (vatRegistration == null) {
            throw new IllegalArgumentException("Choose whether the restaurant is VAT-registered.");
        }
        return new TaxSettings(vatRegistration, requiredName(registeredName), normalizedTin(tin),
                text(businessAddress, "businessAddress"), normalizedBranchCode(branchCode),
                text(birPermit, "birPermit"), text(invoiceSeries, "invoiceSeries"));
    }

    /**
     * True only once permit information is entered. An invoice series on its own is not official, and nothing here
     * claims the BIR accredited the format itself.
     */
    public boolean official() {
        return birPermit != null && !birPermit.isBlank();
    }

    /** The TIN as a receipt prints it, {@code NNN-NNN-NNN} or {@code NNN-NNN-NNN-NNN}, or null when unset. */
    public String formattedTin() {
        if (tin == null) {
            return null;
        }
        StringBuilder formatted = new StringBuilder(tin.substring(0, 3)).append('-')
                .append(tin, 3, 6).append('-').append(tin, 6, 9);
        if (tin.length() > 9) {
            formatted.append('-').append(tin.substring(9));
        }
        return formatted.toString();
    }

    private static String requiredName(String registeredName) {
        if (registeredName == null || registeredName.isBlank()) {
            throw new IllegalArgumentException("Enter the registered business name.");
        }
        String trimmed = registeredName.strip();
        if (trimmed.length() > NAME_MAX || trimmed.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(
                    "Keep registeredName to 200 characters without control characters.");
        }
        return trimmed;
    }

    private static String normalizedTin(String tin) {
        if (tin == null || tin.isBlank()) {
            return null;
        }
        String written = tin.strip();
        if (!WRITTEN_TIN.matcher(written).matches()) {
            throw new IllegalArgumentException("Enter the TIN as 9 or 12 digits, for example 123-456-789-000.");
        }
        String digits = written.replaceAll("[- ]", "");
        if (digits.length() != 9 && digits.length() != 12) {
            throw new IllegalArgumentException("Enter the TIN as 9 or 12 digits, for example 123-456-789-000.");
        }
        return digits;
    }

    private static String normalizedBranchCode(String branchCode) {
        if (branchCode == null || branchCode.isBlank()) {
            return null;
        }
        String trimmed = branchCode.strip();
        if (!BRANCH_CODE.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Enter the branch code as 3 to 5 digits.");
        }
        return trimmed;
    }

    private static String text(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.strip();
        if (trimmed.codePointCount(0, trimmed.length()) > TEXT_MAX
                || trimmed.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(
                    "Keep " + field + " to 300 characters without control characters.");
        }
        return trimmed;
    }
}
