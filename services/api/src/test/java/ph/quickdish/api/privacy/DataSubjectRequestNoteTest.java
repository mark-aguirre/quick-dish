package ph.quickdish.api.privacy;
import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
/**
 * The register's note column rejects every control character, a newline included, so a note merged from the
 * intake and a later step must never carry one.
 */
class DataSubjectRequestNoteTest {
    @Test
    void anIntakeNoteAndALaterNoteAreJoinedWithoutAControlCharacter() {
        String merged = DataSubjectRequestStore.mergeNote("Asked for a copy", "Card shown at the counter");
        assertThat(merged).isEqualTo("Asked for a copy | Card shown at the counter");
        assertThat(merged).doesNotContainPattern("\\p{Cntrl}");
    }
    @Test
    void aNoteWithNothingBeforeItIsKeptAsItIs() {
        assertThat(DataSubjectRequestStore.mergeNote(null, "  Card shown  ")).isEqualTo("Card shown");
    }
    @Test
    void aBlankAdditionLeavesTheExistingNoteAlone() {
        assertThat(DataSubjectRequestStore.mergeNote("Asked for a copy", "  ")).isEqualTo("Asked for a copy");
    }
    @Test
    void controlCharactersAreReplacedAndTheResultFitsTheColumn() {
        String merged = DataSubjectRequestStore.mergeNote("a\nb", "x".repeat(2000));
        assertThat(merged).doesNotContainPattern("\\p{Cntrl}");
        assertThat(merged).hasSize(DataSubjectRequestStore.NOTE_MAX);
    }
}
