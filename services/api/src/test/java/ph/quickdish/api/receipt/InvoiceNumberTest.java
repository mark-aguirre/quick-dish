package ph.quickdish.api.receipt;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import ph.quickdish.api.tenant.TaxSettings;
import ph.quickdish.api.tenant.VatRegistration;

/**
 * The printed invoice number: a restaurant's own prefix and the first number of its authorized series, applied to
 * a counter this product never changes. The width case is the one that matters, because the stored column is 20
 * characters and {@code %010d} is a minimum rather than a maximum.
 */
class InvoiceNumberTest {

    @Test
    void aRestaurantWithNoSeriesPrintsTheCounterUnchanged() {
        assertThat(InvoiceNumber.of(null, 1, 1)).isEqualTo("0000000001");
        assertThat(InvoiceNumber.of(null, 1, 42)).isEqualTo("0000000042");
    }

    @Test
    void thePrefixAndTheStartOffsetAreBothApplied() {
        assertThat(InvoiceNumber.of("OR", 1, 7)).isEqualTo("OR0000000007");
        assertThat(InvoiceNumber.of("OR-", 5_001, 1)).isEqualTo("OR-0000005001");
        assertThat(InvoiceNumber.of("OR-", 5_001, 2)).isEqualTo("OR-0000005002");
    }

    @Test
    void theWidestNumberTheSeriesBoundAllowsStillFitsTheStoredColumn() {
        assertThat(InvoiceNumber.of("ABCDEFGH", TaxSettings.SERIES_MAX, 1)).hasSize(18);
        // The counter pushing the sum past the bound renders in eleven digits, which is the 19-character worst
        // case the bound still allows, and 19 is inside the 20 the column holds.
        assertThat(InvoiceNumber.of("ABCDEFGH", TaxSettings.SERIES_MAX, 2)).hasSize(19);
    }

    @Test
    void aSeriesStartOutsideTheBoundIsRefusedByValidationRatherThanByTheDatabase() {
        assertThat(seriesStartAccepted(TaxSettings.SERIES_MAX)).isTrue();
        assertThat(seriesStartAccepted(TaxSettings.SERIES_MAX + 1)).isFalse();
        assertThat(seriesStartAccepted(0L)).isFalse();
    }

    @Test
    void exhaustionIsReportedAndNeverBlocksTheNumberItself() {
        TaxSettings tax = series(1_000L, 1_100L);

        assertThat(tax.exhaustedAt(100)).isFalse();
        assertThat(tax.exhaustedAt(101)).isFalse();
        assertThat(tax.exhaustedAt(102)).isTrue();
        assertThat(InvoiceNumber.of(tax.invoiceSeriesPrefix(), tax.invoiceSeriesStart(), 102))
                .isEqualTo("OR0000001101");
    }

    @Test
    void aSeriesWithNoStatedEndIsNeverExhausted() {
        assertThat(series(1L, null).exhaustedAt(9_999_999L)).isFalse();
    }

    private static boolean seriesStartAccepted(long start) {
        try {
            series(start, null);
            return true;
        } catch (IllegalArgumentException refused) {
            return false;
        }
    }

    private static TaxSettings series(Long start, Long end) {
        return TaxSettings.of(VatRegistration.VAT_REGISTERED, "Casa Verde", null, null, null, null, null, null,
                null, null, null, null, null, "OR", start, end);
    }
}
