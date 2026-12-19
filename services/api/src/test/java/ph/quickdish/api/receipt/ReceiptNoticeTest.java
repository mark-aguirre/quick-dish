package ph.quickdish.api.receipt;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The standing copy: a receipt always says what it is not, and only a permit makes it official. */
class ReceiptNoticeTest {

    @Test
    void theNoticeIsNeverEmptyAndNeverClaimsAccreditation() {
        assertThat(ReceiptNotice.NOTICE).isNotBlank()
                .contains("not a BIR-accredited")
                .contains("accountant");
    }

    @Test
    void onlyPermitInformationMakesAReceiptOfficial() {
        assertThat(ReceiptNotice.official(null, "Permit 0123-456")).isTrue();
        assertThat(ReceiptNotice.official(null, null)).isFalse();
        assertThat(ReceiptNotice.official("   ", "   ")).isFalse();
    }

    @Test
    void aPermitNumberOnItsOwnIsEnoughAndStillClaimsNoAccreditation() {
        assertThat(ReceiptNotice.official("FP012025-0001-00001", null)).isTrue();
        assertThat(ReceiptNotice.NOTICE).doesNotContain("is a BIR-accredited");
    }
}
