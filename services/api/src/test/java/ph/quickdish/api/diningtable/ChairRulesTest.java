package ph.quickdish.api.diningtable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.web.ApiProblemException;

class ChairRulesTest {

    @Test
    void normalizesOneToTwentyUniqueChairLabels() {
        assertThat(ChairRules.labels(List.of("  Chair 01 ", "Window Seat")))
                .containsExactly("Chair 01", "Window Seat");
        assertThat(ChairRules.labels(List.of("Chair 01"))).containsExactly("Chair 01");
        assertThat(ChairRules.labels(java.util.stream.IntStream.rangeClosed(1, 20)
                .mapToObj(number -> "Chair %02d".formatted(number)).toList())).hasSize(20);
    }

    @Test
    void rejectsInvalidCountsLabelsAndCaseInsensitiveDuplicates() {
        assertThatThrownBy(() -> ChairRules.labels(List.of())).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> ChairRules.labels(java.util.stream.IntStream.rangeClosed(1, 21)
                .mapToObj(number -> "Chair %02d".formatted(number)).toList()))
                .isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> ChairRules.labels(List.of("Chair 01", " chair 01 ")))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("unique");
        for (String invalid : List.of("", "   ", "x".repeat(41), "Line\nbreak")) {
            assertThatThrownBy(() -> ChairRules.label(invalid)).isInstanceOf(ApiProblemException.class);
        }
    }
}
