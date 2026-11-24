package ph.quickdish.api.diningtable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CustomerLinksTest {

    private static final String SCENE = "AbCdEfGhIjKlMnOpQrStUvWxYz012345";

    @Test
    void buildsTheSceneAddressUnderTheConfiguredOrigin() {
        assertThat(new CustomerLinks("https://order.quickdish.ph").sceneUrl(SCENE))
                .isEqualTo("https://order.quickdish.ph/t/" + SCENE);
    }

    @Test
    void buildsTheOrderReturnAddressFromThePublicIdOnlyWithAnOutcomeHint() {
        java.util.UUID id = java.util.UUID.fromString("0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90");
        CustomerLinks links = new CustomerLinks("https://order.quickdish.ph/");

        assertThat(links.orderReturnUrl(id, false))
                .isEqualTo("https://order.quickdish.ph/order/0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90/return?outcome=success");
        assertThat(links.orderReturnUrl(id, true))
                .isEqualTo("https://order.quickdish.ph/order/0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90/return?outcome=cancelled");
    }

    @Test
    void ignoresTrailingSlashesAndKeepsAnOptionalPathPrefix() {
        assertThat(new CustomerLinks(" https://quickdish.ph/app// ").sceneUrl(SCENE))
                .isEqualTo("https://quickdish.ph/app/t/" + SCENE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:3000", "http://127.0.0.1:3000", "http://[::1]:3000"})
    void allowsPlainHttpOnlyForLocalHosts(String base) {
        assertThat(new CustomerLinks(base).sceneUrl(SCENE)).startsWith(base + "/t/");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "order.quickdish.ph", "ftp://order.quickdish.ph", "http://order.quickdish.ph",
            "https://", "https://user:secret@order.quickdish.ph", "https://order.quickdish.ph?x=1",
            "https://order.quickdish.ph#frag", "javascript:alert(1)", "https://bad host"})
    void refusesToStartWithAnUnsafeOrMissingOrigin(String base) {
        assertThatThrownBy(() -> new CustomerLinks(base)).isInstanceOf(IllegalStateException.class)
                .message().contains("CUSTOMER_BASE_URL").doesNotContain("secret");
    }

    @Test
    void refusesANullOrigin() {
        assertThatThrownBy(() -> new CustomerLinks(null)).isInstanceOf(IllegalStateException.class);
    }
}
