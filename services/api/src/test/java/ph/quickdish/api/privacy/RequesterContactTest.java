package ph.quickdish.api.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Where the answer to a request is sent, and the mask the register shows instead of it. */
class RequesterContactTest {

    @Test
    void anEmailIsLowerCasedAndMaskedToItsFirstLetterAndDomain() {
        RequesterContact.Normalized contact = RequesterContact.of("  Juan.Dela.Cruz@Example.COM ");

        assertThat(contact.value()).isEqualTo("juan.dela.cruz@example.com");
        assertThat(contact.masked()).isEqualTo("j***@example.com");
    }

    @Test
    void aPhoneNumberKeepsItsLastTwoDigitsAndNothingElse() {
        RequesterContact.Normalized contact = RequesterContact.of("+63 917 555 1234");

        assertThat(contact.value()).isEqualTo("+639175551234");
        assertThat(contact.masked()).isEqualTo("+**********34");
    }

    @Test
    void aLocalPhoneNumberIsAcceptedWithoutACountryCode() {
        RequesterContact.Normalized contact = RequesterContact.of("(02) 8123-4567");

        assertThat(contact.value()).isEqualTo("0281234567");
        assertThat(contact.masked()).isEqualTo("********67");
    }

    @Test
    void aMaskNeverCarriesEnoughToReachThePerson() {
        // The point of the mask: a register full of them is not a contact list.
        assertThat(RequesterContact.of("ana@example.org").masked()).doesNotContain("ana");
        assertThat(RequesterContact.of("+639175551234").masked()).doesNotContain("9175551");
    }

    @ParameterizedTest
    @ValueSource(strings = {"no-at-sign", "@example.com", "ana@", "ana@localhost", "12345", "+", "ab",
            "0917 555 1234 5678 9012 3456"})
    void anythingThatIsNeitherAnAddressNorANumberIsRefused(String raw) {
        assertThatThrownBy(() -> RequesterContact.of(raw))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aRefusalNeverEchoesTheValueItRefused() {
        String secret = "definitely-not-a-contact";

        assertThatThrownBy(() -> RequesterContact.of(secret))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining(secret);
    }

    @Test
    void aMissingContactIsRefusedRatherThanStoredEmpty() {
        assertThatThrownBy(() -> RequesterContact.of(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RequesterContact.of("   "))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
