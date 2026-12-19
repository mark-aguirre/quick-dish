package ph.quickdish.api.tenant;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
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
 *
 * <p>The structured permit fields sit <strong>beside</strong> the free-text {@code birPermit} and
 * {@code invoiceSeries}, not instead of them: a restaurant may already have typed text that receipts froze onto
 * issued documents, and parsing free text into tax fields is a guess no product should make. The series is a
 * printed prefix plus a one-time start offset over the gap-free counter, bounded so the rendered number always
 * fits the receipt's own column. None of it claims that QuickDish is BIR-accredited; that sentence is
 * {@code ReceiptNotice}'s and is printed whatever is entered here.
 */
public record TaxSettings(
        VatRegistration vatRegistration,
        String registeredName,
        String tin,
        String businessAddress,
        String branchCode,
        String birPermit,
        String invoiceSeries,
        String birPermitNumber,
        LocalDate birPermitIssuedOn,
        LocalDate birPermitValidUntil,
        String birMin,
        String birSerialNumber,
        String birAccreditationNumber,
        String invoiceSeriesPrefix,
        long invoiceSeriesStart,
        Long invoiceSeriesEnd) {

    /** The written forms an administrator may type: separators are optional and may be dashes or spaces. */
    private static final Pattern WRITTEN_TIN = Pattern.compile("[0-9]{3}[- ]?[0-9]{3}[- ]?[0-9]{3}([- ]?[0-9]{3,5})?");
    private static final Pattern BRANCH_CODE = Pattern.compile("[0-9]{3,5}");
    private static final Pattern SERIES_PREFIX = Pattern.compile("[A-Z0-9-]{1,8}");
    private static final int NAME_MAX = 200;
    private static final int TEXT_MAX = 300;
    private static final int PERMIT_NUMBER_MAX = 60;
    private static final int MACHINE_FIELD_MAX = 40;

    /**
     * The first and last number a series may state. Eight prefix characters plus a ten-digit number is 18, and the
     * worst case this bound still allows — the counter pushing the sum past 9999999999, which renders in eleven
     * digits — is 19, so the printed number can never outgrow {@code receipts.receipt_number}.
     */
    public static final long SERIES_MIN = 1L;
    public static final long SERIES_MAX = 9_999_999_999L;

    public TaxSettings {
        Objects.requireNonNull(vatRegistration, "vatRegistration");
    }

    /** The tax identity of a restaurant that has never opened the Tax and BIR card. */
    public static TaxSettings none() {
        return new TaxSettings(VatRegistration.VAT_REGISTERED, null, null, null, null, null, null, null, null,
                null, null, null, null, null, SERIES_MIN, null);
    }

    /**
     * The original block alone: a tax identity with no structured permit fields and the series every restaurant
     * started with, which is a start of 1 and no prefix. It is what a restaurant that has only ever filled in the
     * free-text fields has, and the printed number of such a restaurant is the counter unchanged.
     *
     * @throws IllegalArgumentException with a message naming the field, never echoing the value
     */
    public static TaxSettings of(VatRegistration vatRegistration, String registeredName, String tin,
            String businessAddress, String branchCode, String birPermit, String invoiceSeries) {
        return of(vatRegistration, registeredName, tin, businessAddress, branchCode, birPermit, invoiceSeries,
                null, null, null, null, null, null, null, null, null);
    }

    /**
     * Normalizes and checks what an administrator typed: text is trimmed and blank becomes null, the TIN is reduced
     * to its digits, and every bound is enforced here rather than at each caller.
     *
     * @throws IllegalArgumentException with a message naming the field, never echoing the value
     */
    public static TaxSettings of(VatRegistration vatRegistration, String registeredName, String tin,
            String businessAddress, String branchCode, String birPermit, String invoiceSeries,
            String birPermitNumber, LocalDate birPermitIssuedOn, LocalDate birPermitValidUntil, String birMin,
            String birSerialNumber, String birAccreditationNumber, String invoiceSeriesPrefix,
            Long invoiceSeriesStart, Long invoiceSeriesEnd) {
        if (vatRegistration == null) {
            throw new IllegalArgumentException("Choose whether the restaurant is VAT-registered.");
        }
        long start = seriesStart(invoiceSeriesStart);
        return new TaxSettings(vatRegistration, requiredName(registeredName), normalizedTin(tin),
                text(businessAddress, "businessAddress"), normalizedBranchCode(branchCode),
                text(birPermit, "birPermit"), text(invoiceSeries, "invoiceSeries"),
                boundedText(birPermitNumber, "birPermitNumber", PERMIT_NUMBER_MAX),
                birPermitIssuedOn, validUntil(birPermitIssuedOn, birPermitValidUntil),
                boundedText(birMin, "birMin", MACHINE_FIELD_MAX),
                boundedText(birSerialNumber, "birSerialNumber", MACHINE_FIELD_MAX),
                boundedText(birAccreditationNumber, "birAccreditationNumber", PERMIT_NUMBER_MAX),
                seriesPrefix(invoiceSeriesPrefix), start, seriesEnd(start, invoiceSeriesEnd));
    }

    /**
     * True only once permit information is entered, as a permit number or as the legacy free text. An invoice
     * series on its own is not a permit, and nothing here claims the BIR accredited the format itself.
     */
    public boolean official() {
        return present(birPermitNumber) || present(birPermit);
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

    /** Whether the number this series would print has passed the last number the permit authorises. */
    public boolean exhaustedAt(long sequenceNumber) {
        return invoiceSeriesEnd != null && printedNumberAt(sequenceNumber) > invoiceSeriesEnd;
    }

    /** The number this series prints for one counter value: the start offset applied to the sequence. */
    public long printedNumberAt(long sequenceNumber) {
        return Math.addExact(Math.subtractExact(invoiceSeriesStart, 1L), sequenceNumber);
    }

    /**
     * Which of the permit fields differ between two identities, by name, for the audit trail. Names only: a permit
     * number is the restaurant's registration data and has no place in a trail row's details.
     */
    public static List<String> changedPermitFields(TaxSettings before, TaxSettings after) {
        List<String> changed = new ArrayList<>(7);
        addIfChanged(changed, "birPermit", before.birPermit, after.birPermit);
        addIfChanged(changed, "birPermitNumber", before.birPermitNumber, after.birPermitNumber);
        addIfChanged(changed, "birPermitIssuedOn", before.birPermitIssuedOn, after.birPermitIssuedOn);
        addIfChanged(changed, "birPermitValidUntil", before.birPermitValidUntil, after.birPermitValidUntil);
        addIfChanged(changed, "birMin", before.birMin, after.birMin);
        addIfChanged(changed, "birSerialNumber", before.birSerialNumber, after.birSerialNumber);
        addIfChanged(changed, "birAccreditationNumber", before.birAccreditationNumber,
                after.birAccreditationNumber);
        return List.copyOf(changed);
    }

    /** Which of the series fields differ between two identities, by name, for the audit trail. */
    public static List<String> changedSeriesFields(TaxSettings before, TaxSettings after) {
        List<String> changed = new ArrayList<>(4);
        addIfChanged(changed, "invoiceSeries", before.invoiceSeries, after.invoiceSeries);
        addIfChanged(changed, "invoiceSeriesPrefix", before.invoiceSeriesPrefix, after.invoiceSeriesPrefix);
        addIfChanged(changed, "invoiceSeriesStart", before.invoiceSeriesStart, after.invoiceSeriesStart);
        addIfChanged(changed, "invoiceSeriesEnd", before.invoiceSeriesEnd, after.invoiceSeriesEnd);
        return List.copyOf(changed);
    }

    /** Whether the series range itself moved, which is the change a restaurant that has issued cannot make. */
    public static boolean seriesRangeMoved(TaxSettings before, TaxSettings after) {
        return before.invoiceSeriesStart != after.invoiceSeriesStart
                || !Objects.equals(before.invoiceSeriesEnd, after.invoiceSeriesEnd);
    }

    private static void addIfChanged(List<String> changed, String field, Object before, Object after) {
        if (!Objects.equals(before, after)) {
            changed.add(field);
        }
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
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

    private static String seriesPrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return null;
        }
        String trimmed = prefix.strip();
        if (!SERIES_PREFIX.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                    "Enter invoiceSeriesPrefix as 1 to 8 characters of A-Z, 0-9 and hyphens.");
        }
        return trimmed;
    }

    /** An absent start is 1, which prints the counter unchanged and is what every existing series already is. */
    private static long seriesStart(Long start) {
        if (start == null) {
            return SERIES_MIN;
        }
        if (start < SERIES_MIN || start > SERIES_MAX) {
            throw new IllegalArgumentException(
                    "Enter invoiceSeriesStart between 1 and " + SERIES_MAX + ".");
        }
        return start;
    }

    private static Long seriesEnd(long start, Long end) {
        if (end == null) {
            return null;
        }
        if (end < start || end > SERIES_MAX) {
            throw new IllegalArgumentException(
                    "Enter invoiceSeriesEnd between invoiceSeriesStart and " + SERIES_MAX + ".");
        }
        return end;
    }

    private static LocalDate validUntil(LocalDate issuedOn, LocalDate validUntil) {
        if (validUntil != null && issuedOn != null && validUntil.isBefore(issuedOn)) {
            throw new IllegalArgumentException(
                    "Enter birPermitValidUntil on or after birPermitIssuedOn.");
        }
        return validUntil;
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

    private static String boundedText(String value, String field, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.strip();
        if (trimmed.codePointCount(0, trimmed.length()) > max
                || trimmed.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(
                    "Keep " + field + " to " + max + " characters without control characters.");
        }
        return trimmed;
    }
}
