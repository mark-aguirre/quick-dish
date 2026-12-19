package ph.quickdish.api.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The bounds of one restaurant's privacy program. They are stated again as check constraints in {@code V37},
 * because a statutory minimum should not be enforceable and editable by the same person.
 */
class PrivacyProgramTest {

    private static final Instant CUTOFF = Instant.parse("2026-01-01T00:00:00Z");

    @ParameterizedTest
    @ValueSource(ints = {0, 30, 365, 1095, 1215, 3651, 10_000})
    void aClaimEvidencePeriodOutsideItsBoundsIsRefused(int days) {
        assertThatThrownBy(() -> program(days, 1095, 1095))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("claimEvidenceRetentionDays")
                .hasMessageContaining("1216")
                .hasMessageContaining("3650");
    }

    @Test
    void theFloorAndTheCeilingThemselvesAreAccepted() {
        assertThat(program(PrivacyProgram.CLAIM_EVIDENCE_MIN_DAYS, 365, 365).claimEvidenceRetentionDays())
                .isEqualTo(1216);
        assertThat(program(PrivacyProgram.MAX_DAYS, PrivacyProgram.MAX_DAYS, PrivacyProgram.MAX_DAYS)
                .dsrRecordRetentionDays()).isEqualTo(3650);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 364, 3651})
    void aStaffOrRegisterPeriodOutsideItsBoundsIsRefused(int days) {
        assertThatThrownBy(() -> program(1825, days, 1095))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("staffChangeRetentionDays");
        assertThatThrownBy(() -> program(1825, 1095, days))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dsrRecordRetentionDays");
    }

    @Test
    void theOfficerAddressIsTrimmedAndLowerCasedLikeEveryOtherAddressThisProductStores() {
        PrivacyProgram program = new PrivacyProgram(1825, 1095, 1095, "  Ana Reyes ",
                " DPO@CasaVerde.PH ", " +63 917 555 1234 ", " NPC-2026-0001 ", CUTOFF);

        assertThat(program.dpoEmail()).isEqualTo("dpo@casaverde.ph");
        assertThat(program.dpoName()).isEqualTo("Ana Reyes");
        assertThat(program.npcRegistrationNumber()).isEqualTo("NPC-2026-0001");
    }

    @Test
    void aBlankContactFieldClearsItRatherThanStoringWhitespace() {
        PrivacyProgram program = new PrivacyProgram(1825, 1095, 1095, "   ", "  ", "", "  ", CUTOFF);

        assertThat(program.dpoName()).isNull();
        assertThat(program.dpoEmail()).isNull();
        assertThat(program.dpoContactPresent()).isFalse();
    }

    @Test
    void publicationNeedsBothANameAndAnAddress() {
        // Either half alone names nobody a data subject can actually reach.
        assertThat(contact("Ana Reyes", null).dpoContactPresent()).isFalse();
        assertThat(contact(null, "dpo@casaverde.ph").dpoContactPresent()).isFalse();
        assertThat(contact("Ana Reyes", "dpo@casaverde.ph").dpoContactPresent()).isTrue();
    }

    @Test
    void anAddressThatIsNotAnAddressIsRefused() {
        assertThatThrownBy(() -> contact("Ana Reyes", "dpo-at-casaverde"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dpoEmail");
    }

    @Test
    void theRetentionPeriodTheNoticeStatesIsTheRestaurantsOwn() {
        assertThat(program(1825, 1095, 1095).claimEvidenceRetentionYears()).isEqualTo(5);
        assertThat(program(1216, 1095, 1095).claimEvidenceRetentionYears()).isEqualTo(3);
        assertThat(program(3650, 1095, 1095).claimEvidenceRetentionYears()).isEqualTo(10);
    }

    private static PrivacyProgram program(int claimEvidenceDays, int staffChangeDays, int dsrRecordDays) {
        return new PrivacyProgram(claimEvidenceDays, staffChangeDays, dsrRecordDays, null, null, null, null,
                CUTOFF);
    }

    private static PrivacyProgram contact(String name, String email) {
        return new PrivacyProgram(1825, 1095, 1095, name, email, null, null, CUTOFF);
    }
}
