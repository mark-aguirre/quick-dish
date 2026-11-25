package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ProviderIdsTest {

    @Test
    void keepsThePrefixAndTheLastFourCharactersOnly() {
        assertThat(ProviderIds.mask("cs_0123456789abcdef0123456789abcdef")).isEqualTo("cs_****cdef");
        assertThat(ProviderIds.mask("pay_AbCdEfGhIjKl")).isEqualTo("pay_****IjKl");
    }

    @Test
    void hidesEverythingWhenTheIdentifierIsTooShortToHideAnythingElse() {
        assertThat(ProviderIds.mask("cs_1234567")).isEqualTo("****");
        assertThat(ProviderIds.mask("cs_")).isEqualTo("****");
        assertThat(ProviderIds.mask("")).isEqualTo("****");
    }

    @Test
    void doesNotTrustAPrefixThatIsNotOne() {
        assertThat(ProviderIds.mask("0123456789abcdef0123456789abcdef")).isEqualTo("****");
        assertThat(ProviderIds.mask("_0123456789abcdef")).isEqualTo("****");
        assertThat(ProviderIds.mask("sk_live_0123456789abcdef")).isEqualTo("sk_****cdef");
    }

    @Test
    void nullStaysNull() {
        assertThat(ProviderIds.mask(null)).isNull();
    }
}
