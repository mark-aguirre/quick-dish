package ph.quickdish.api.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The tax identity's own rules: how a TIN may be written, what it is stored and printed as, and which fields a
 * restaurant may leave empty. Pure strings and no database, so every format case is one assertion.
 */
class TaxSettingsValidationTest {

    @ParameterizedTest
    @ValueSource(strings = {"123-456-789", "123456789", "123 456 789"})
    void aTinIsAcceptedHoweverItIsWrittenAndStoredAsDigits(String written) {
        TaxSettings tax = tax(written);

        assertThat(tax.tin()).isEqualTo("123456789");
        assertThat(tax.formattedTin()).isEqualTo("123-456-789");
    }

    @ParameterizedTest
    @ValueSource(strings = {"123-456-789-000", "123456789000", "123 456 789 000"})
    void theBranchSuffixMakesItTwelveDigits(String written) {
        TaxSettings tax = tax(written);

        assertThat(tax.tin()).isEqualTo("123456789000");
        assertThat(tax.formattedTin()).isEqualTo("123-456-789-000");
    }

    @ParameterizedTest
    @ValueSource(strings = {"12345678", "1234567890", "1234567890123", "12a456789", "123-456-78x",
            "123--456-789"})
    void aTinThatIsNotNineOrTwelveDigitsIsRefused(String written) {
        assertThatThrownBy(() -> tax(written))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TIN");
    }

    @Test
    void aBlankTinIsNoTinAtAllRatherThanAFailure() {
        assertThat(tax(null).tin()).isNull();
        assertThat(tax("  ").tin()).isNull();
        assertThat(tax(null).formattedTin()).isNull();
    }

    @Test
    void theRegisteredNameIsRequiredAndTrimmed() {
        assertThat(TaxSettings.of(VatRegistration.VAT_REGISTERED, "  Casa Verde Foods Inc.  ", null, null, null,
                null, null).registeredName()).isEqualTo("Casa Verde Foods Inc.");
        assertThatThrownBy(() -> TaxSettings.of(VatRegistration.VAT_REGISTERED, "   ", "123456789", null, null,
                null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("registered business name");
    }

    @ParameterizedTest
    @ValueSource(strings = {"12", "123456", "12a", "abc"})
    void aBranchCodeIsThreeToFiveDigits(String branchCode) {
        assertThatThrownBy(() -> TaxSettings.of(VatRegistration.VAT_REGISTERED, "Casa Verde", null, null,
                branchCode, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("branch code");
        assertThat(TaxSettings.of(VatRegistration.VAT_REGISTERED, "Casa Verde", null, null, "0001", null, null)
                .branchCode()).isEqualTo("0001");
    }

    @Test
    void freeTextIsTrimmedBoundedAndRefusesControlCharacters() {
        TaxSettings tax = TaxSettings.of(VatRegistration.VAT_REGISTERED, "Casa Verde", null, "  12 Mabini St.  ",
                null, "  Permit 0123-456  ", "   ");

        assertThat(tax.businessAddress()).isEqualTo("12 Mabini St.");
        assertThat(tax.birPermit()).isEqualTo("Permit 0123-456");
        assertThat(tax.invoiceSeries()).isNull();
        assertThatThrownBy(() -> TaxSettings.of(VatRegistration.VAT_REGISTERED, "Casa Verde", null,
                "12 Mabini\u0007St.", null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("businessAddress");
        assertThatThrownBy(() -> TaxSettings.of(VatRegistration.VAT_REGISTERED, "Casa Verde", null,
                "x".repeat(301), null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void onlyAPermitMakesAReceiptOfficial() {
        assertThat(TaxSettings.of(VatRegistration.VAT_REGISTERED, "Casa Verde", null, null, null, null,
                "Series 0001-5000").official()).isFalse();
        assertThat(TaxSettings.of(VatRegistration.VAT_REGISTERED, "Casa Verde", null, null, null,
                "Permit 0123-456", null).official()).isTrue();
        assertThat(TaxSettings.none().official()).isFalse();
    }

    @Test
    void aPermitNumberOnItsOwnAlsoMakesAReceiptOfficial() {
        assertThat(permit("FP012025-0001-00001", null, null).official()).isTrue();
        assertThat(permit(null, null, null).official()).isFalse();
    }

    @Test
    void thePermitFieldsAreTrimmedAndBounded() {
        TaxSettings tax = permit("  FP012025-0001-00001  ", "  MIN-0001  ", "  SER-99  ");

        assertThat(tax.birPermitNumber()).isEqualTo("FP012025-0001-00001");
        assertThat(tax.birMin()).isEqualTo("MIN-0001");
        assertThat(tax.birSerialNumber()).isEqualTo("SER-99");
        assertThatThrownBy(() -> permit("x".repeat(61), null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("birPermitNumber");
        assertThatThrownBy(() -> permit(null, "x".repeat(41), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("birMin");
        assertThatThrownBy(() -> permit(null, null, "SER\u000799"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("birSerialNumber");
    }

    @Test
    void aPermitCannotExpireBeforeItWasIssued() {
        assertThatThrownBy(() -> TaxSettings.of(VatRegistration.VAT_REGISTERED, "Casa Verde", null, null, null,
                null, null, "FP01", LocalDate.of(2026, 1, 1), LocalDate.of(2025, 12, 31), null, null, null, null,
                null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("birPermitValidUntil");
    }

    @ParameterizedTest
    @ValueSource(strings = {"or", "OR_1", "ABCDEFGHI", "OR 1"})
    void aSeriesPrefixIsOneToEightUppercaseCharactersDigitsOrHyphens(String prefix) {
        assertThatThrownBy(() -> series(prefix, 1L, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invoiceSeriesPrefix");
        assertThat(series("OR-2026", 1L, null).invoiceSeriesPrefix()).isEqualTo("OR-2026");
    }

    @Test
    void theSeriesRangeIsBoundedSoThePrintedNumberAlwaysFitsItsColumn() {
        assertThat(series(null, null, null).invoiceSeriesStart()).isEqualTo(1);
        assertThat(series(null, TaxSettings.SERIES_MAX, null).invoiceSeriesStart())
                .isEqualTo(TaxSettings.SERIES_MAX);
        assertThatThrownBy(() -> series(null, TaxSettings.SERIES_MAX + 1, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invoiceSeriesStart");
        assertThatThrownBy(() -> series(null, 0L, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invoiceSeriesStart");
    }

    @Test
    void aSeriesEndIsNeverBelowItsStart() {
        assertThat(series(null, 1_000L, 2_000L).invoiceSeriesEnd()).isEqualTo(2_000L);
        assertThatThrownBy(() -> series(null, 1_000L, 999L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invoiceSeriesEnd");
    }

    @Test
    void changedFieldsAreReportedByGroupAndByNameOnly() {
        TaxSettings before = TaxSettings.none();
        TaxSettings after = TaxSettings.of(VatRegistration.VAT_REGISTERED, "Casa Verde", null, null, null, null,
                null, "FP01", null, null, null, null, null, "OR", 5_001L, null);

        assertThat(TaxSettings.changedPermitFields(before, after)).containsExactly("birPermitNumber");
        assertThat(TaxSettings.changedSeriesFields(before, after))
                .containsExactly("invoiceSeriesPrefix", "invoiceSeriesStart");
        assertThat(TaxSettings.seriesRangeMoved(before, after)).isTrue();
        assertThat(TaxSettings.seriesRangeMoved(before, before)).isFalse();
    }

    @Test
    void aRestaurantThatEnteredNothingReadsAsVatRegistered() {
        assertThat(TaxSettings.none().vatRegistration()).isEqualTo(VatRegistration.VAT_REGISTERED);
        assertThat(VatRegistration.orDefault(null)).isEqualTo(VatRegistration.VAT_REGISTERED);
        assertThat(VatRegistration.orDefault("NON_VAT")).isEqualTo(VatRegistration.NON_VAT);
        assertThat(VatRegistration.NON_VAT.vatRegistered()).isFalse();
    }

    private static TaxSettings tax(String tin) {
        return TaxSettings.of(VatRegistration.VAT_REGISTERED, "Casa Verde Foods Inc.", tin, null, null, null,
                null);
    }

    private static TaxSettings permit(String permitNumber, String min, String serialNumber) {
        return TaxSettings.of(VatRegistration.VAT_REGISTERED, "Casa Verde", null, null, null, null, null,
                permitNumber, null, null, min, serialNumber, null, null, null, null);
    }

    private static TaxSettings series(String prefix, Long start, Long end) {
        return TaxSettings.of(VatRegistration.VAT_REGISTERED, "Casa Verde", null, null, null, null, null, null,
                null, null, null, null, null, prefix, start, end);
    }
}
