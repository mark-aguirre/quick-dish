package ph.quickdish.api.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RestaurantSlugValidationTest {

    @Test
    void trimsAndLowercasesToAnAsciiSlug() {
        assertThat(Restaurant.create("  Casa-Verde-1 ", "Casa Verde").getSlug()).isEqualTo("casa-verde-1");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ca sa",
            "casa_verde",
            "-casa",
            "casa-",
            "casa--verde",
            "ca",
            "caf\u00E9s",
            "\u212Aitchen",
            "casa\u200B",
            "casa\u00A0verde",
            "casa\nverde",
            "\uFF43asa"
    })
    void rejectsSlugsThatAreNotPlainAscii(String slug) {
        assertThatThrownBy(() -> Restaurant.create(slug, "Name")).isInstanceOf(IllegalArgumentException.class);
    }
}
