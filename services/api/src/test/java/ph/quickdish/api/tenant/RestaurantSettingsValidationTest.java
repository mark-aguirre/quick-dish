package ph.quickdish.api.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The rules a restaurant's own settings have to satisfy before anything is written: one display-name rule shared
 * with provisioning, a logo that is only ever cleared or set, and a payment-method selection that is canonical.
 */
class RestaurantSettingsValidationTest {

    @Test
    void theNameIsTrimmedAndKeptAsTheDinerWillReadIt() {
        assertThat(Restaurant.requireValidName("  Casa Verde  ")).isEqualTo("Casa Verde");
        assertThat(Restaurant.requireValidName("Café Mañana")).isEqualTo("Café Mañana");
        assertThat(Restaurant.requireValidName("a")).isEqualTo("a");
        assertThat(Restaurant.requireValidName("x".repeat(120))).hasSize(120);
    }

    @Test
    void aBlankTooLongOrControlCharacterNameIsRefused() {
        for (String name : List.of("", "   ", "\t", "x".repeat(121), "Casa\nVerde", "Casa\u0000Verde",
                "Casa\u007fVerde")) {
            assertThatThrownBy(() -> Restaurant.requireValidName(name)).as("[%s]", name)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("1-120 characters");
        }
        assertThatThrownBy(() -> Restaurant.requireValidName(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void provisioningAndTheSettingsScreenApplyTheSameNameRule() {
        assertThatThrownBy(() -> Restaurant.create("casa-verde", " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1-120 characters");

        Restaurant restaurant = Restaurant.create("casa-verde", "Casa Verde");
        assertThatThrownBy(() -> restaurant.rename("x".repeat(121)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(restaurant.getName()).as("a refused rename changes nothing").isEqualTo("Casa Verde");

        restaurant.rename("  Casa Azul  ");
        assertThat(restaurant.getName()).isEqualTo("Casa Azul");
    }

    @Test
    void theSlugIsNeverChangedByARenameBecausePrintedQrCodesResolveThroughIt() {
        Restaurant restaurant = Restaurant.create(" CASA-Verde ", "Casa Verde");

        restaurant.rename("Casa Azul");

        assertThat(restaurant.getSlug()).isEqualTo("casa-verde");
    }

    @Test
    void theLogoIsEitherOneImageIdOrNothing() {
        Restaurant restaurant = Restaurant.create("casa-verde", "Casa Verde");
        UUID imageId = UUID.randomUUID();

        restaurant.setLogoImageId(imageId);
        assertThat(restaurant.getLogoImageId()).isEqualTo(imageId);

        restaurant.setLogoImageId(null);
        assertThat(restaurant.getLogoImageId()).isNull();
    }

    @Test
    void aPaymentMethodSelectionIsStoredAsTheCanonicalSubsetOrNotAtAll() {
        Restaurant restaurant = Restaurant.create("casa-verde", "Casa Verde");

        assertThat(restaurant.selectedPaymentMethods()).as("a new restaurant follows its setup").isEmpty();

        restaurant.selectPaymentMethods(PaymentMethod.canonicalize(List.of("gcash", "card", "gcash")));
        assertThat(restaurant.selectedPaymentMethods()).contains(List.of("card", "gcash"));

        restaurant.selectPaymentMethods(null);
        assertThat(restaurant.selectedPaymentMethods()).isEmpty();
    }
}
