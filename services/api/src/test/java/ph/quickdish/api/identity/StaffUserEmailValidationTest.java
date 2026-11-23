package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ph.quickdish.api.common.tenant.TenantId;

class StaffUserEmailValidationTest {

    private static StaffUser create(String email) {
        return StaffUser.create(new TenantId(UUID.randomUUID()), email, "Admin", "{argon2id}hash",
                new String[] {"ADMIN"});
    }

    @Test
    void trimsAndLowercasesWithRootLocale() {
        assertThat(create("  Admin.Name+Tag@Example.TEST \n").getEmail()).isEqualTo("admin.name+tag@example.test");
        assertThat(StaffUser.normalizeEmail("TITLE@EXAMPLE.TEST")).isEqualTo("title@example.test");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ad min@example.test",
            "admin@exa mple.test",
            "admin\t@example.test",
            "admin@example.test\u0000",
            "adm\nin@example.test",
            "admin\u00A0@example.test",
            "admin@example.test\u00A0",
            "ad\u200Bmin@example.test",
            "admin\u2028@example.test",
            "\u0130dmin@example.test",
            "admin@example",
            "@example.test",
            "admin@@example.test",
            "admin@.example.test",
            "admin@example..test",
            "admin@-example.test",
            ""
    })
    void rejectsControlWhitespaceNonAsciiAndMalformedEmails(String email) {
        assertThatThrownBy(() -> create(email)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsEmailsLongerThanTheColumn() {
        String tooLong = "a".repeat(64) + "@" + ("b".repeat(60) + ".").repeat(4) + "test";
        assertThat(tooLong.length()).isGreaterThan(254);
        assertThatThrownBy(() -> create(tooLong)).isInstanceOf(IllegalArgumentException.class);
    }
}
