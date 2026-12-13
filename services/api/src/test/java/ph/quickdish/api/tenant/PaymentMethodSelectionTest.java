package ph.quickdish.api.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * What checkout offers: the restaurant's own selection narrowed to what its stored PayMongo credentials support.
 * The credential set is the ceiling, and an empty intersection falls back to it rather than sending the provider an
 * empty {@code payment_method_types}, which it would reject outright.
 */
class PaymentMethodSelectionTest {

    private static final List<String> ALL = List.of("card", "gcash", "paymaya", "qrph");

    @Test
    void wireNamesAreValidatedDeDuplicatedAndReturnedInTheCanonicalOrder() {
        assertThat(PaymentMethod.canonicalize(List.of("qrph", "card", "gcash", "card")))
                .containsExactly("card", "gcash", "qrph");
        assertThat(PaymentMethod.canonicalize(List.of("paymaya"))).containsExactly("paymaya");
        assertThat(PaymentMethod.canonicalize(ALL)).containsExactlyElementsOf(ALL);
    }

    @Test
    void anUnknownEmptyOrNullSelectionIsRefused() {
        assertThatThrownBy(() -> PaymentMethod.canonicalize(List.of("bitcoin")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PaymentMethod.canonicalize(List.of("CARD")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PaymentMethod.canonicalize(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PaymentMethod.canonicalize(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSelectionIsIntersectedWithTheCredentialSet() {
        assertThat(PaymentMethod.effective(List.of("card", "gcash", "qrph"), List.of("gcash", "card")))
                .containsExactly("card", "gcash");
        assertThat(PaymentMethod.effective(List.of("card", "gcash"), List.of("gcash")))
                .containsExactly("gcash");
    }

    @Test
    void aRestaurantThatChoseNothingFollowsItsPayMongoSetup() {
        assertThat(PaymentMethod.effective(List.of("card", "gcash"), null)).containsExactly("card", "gcash");
        assertThat(PaymentMethod.effective(List.of("card", "gcash"), List.of())).containsExactly("card", "gcash");
    }

    @Test
    void anEmptyIntersectionFallsBackToTheCredentialSetSoCheckoutStillWorks() {
        assertThat(PaymentMethod.effective(List.of("card", "gcash"), List.of("qrph")))
                .containsExactly("card", "gcash");
    }

    @Test
    void aMethodTheCredentialsDoNotSupportIsNeverOffered() {
        assertThat(PaymentMethod.effective(List.of("card"), List.of("card", "qrph"))).containsExactly("card");
    }

    @Test
    void withoutCredentialsNothingIsOffered() {
        assertThat(PaymentMethod.effective(List.of(), List.of("card"))).isEmpty();
        assertThat(PaymentMethod.effective(null, null)).isEmpty();
    }

    @Test
    void theEffectiveSetKeepsTheOrderOfTheCredentialSet() {
        assertThat(PaymentMethod.effective(ALL, List.of("qrph", "card"))).containsExactly("card", "qrph");
    }

    @Test
    void theWireNamesAreTheLowercaseOnesTheApiAndDatabaseUse() {
        assertThat(List.of(PaymentMethod.values()).stream().map(PaymentMethod::wireName).toList())
                .containsExactlyElementsOf(ALL);
    }
}
