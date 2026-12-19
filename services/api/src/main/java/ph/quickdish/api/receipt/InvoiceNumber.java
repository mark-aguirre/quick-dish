package ph.quickdish.api.receipt;

/**
 * The printed form of one receipt number: the restaurant's own series prefix, when it has entered one, followed by
 * the gap-free counter offset by the first number of its authorized series and zero-padded to ten digits.
 *
 * <p>The counter is untouched by any of this. Gap-freedom and immutability are properties of the counter, which is
 * already correct under concurrency; a series is presentation plus a one-time offset. A restaurant with no series
 * entered has a start of 1 and no prefix, so {@code start - 1 + sequence = sequence} and its numbers print exactly
 * as they always have.
 *
 * <p>{@code %010d} is a <em>minimum</em> width, not a maximum, which is why
 * {@link ph.quickdish.api.tenant.TaxSettings} bounds the series to 1..9,999,999,999: eight prefix characters plus
 * ten digits is 18 characters, and the worst case that bound still allows — the counter pushing the sum past
 * 9,999,999,999, which renders in eleven digits — is 19, inside the 20 the column holds.
 */
public final class InvoiceNumber {

    /** The sequence is printed zero-padded to ten digits. */
    static final String SEQUENCE_FORMAT = "%010d";

    private InvoiceNumber() {
    }

    /**
     * The number to print and store for one allocation.
     *
     * @param seriesPrefix the restaurant's series prefix as it stands now, or null when it has entered none
     * @param seriesStart the first number of its authorized series; 1 prints the counter unchanged
     * @param sequenceNumber the counter value this receipt was allocated
     */
    public static String of(String seriesPrefix, long seriesStart, long sequenceNumber) {
        long printed = Math.addExact(Math.subtractExact(seriesStart, 1L), sequenceNumber);
        String rendered = SEQUENCE_FORMAT.formatted(printed);
        return seriesPrefix == null || seriesPrefix.isBlank() ? rendered : seriesPrefix + rendered;
    }
}
