package ph.quickdish.api.common.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Template rendering, escaping and the refusal to send a mail with an unreplaced placeholder. */
class EmailTemplatesTest {

    private static final String LINK = "https://app.quickdish.test/invite?code=casa-verde&token=" + "A".repeat(43);
    private static final List<String> TEMPLATES =
            List.of("staff-invite.txt", "staff-invite.html", "staff-password-reset.txt",
                    "staff-password-reset.html");

    private final EmailTemplates templates = new EmailTemplates();

    private static Map<String, String> values() {
        Map<String, String> values = new HashMap<>();
        values.put("name", "Ana Reyes");
        values.put("restaurant", "Casa Verde");
        values.put("link", LINK);
        values.put("expiry", "14 March 2027 at 5:00 PM");
        return values;
    }

    @Test
    void bothTemplatesRenderWithEveryPlaceholderReplaced() {
        for (String name : TEMPLATES) {
            String rendered = templates.render(name, values());

            assertThat(rendered).as(name).doesNotContain("{name}").doesNotContain("{restaurant}")
                    .doesNotContain("{link}").doesNotContain("{expiry}")
                    .contains("Ana Reyes").contains("Casa Verde").contains("14 March 2027 at 5:00 PM");
        }
    }

    @Test
    void theLinkAppearsExactlyOnceInEachPart() {
        for (String name : TEMPLATES) {
            String rendered = templates.render(name, values());
            // In the HTML part the query separator is escaped, which is what an HTML attribute needs; the
            // browser hands the person back the same address.
            String expected = name.endsWith(".html") ? LINK.replace("&", "&amp;") : LINK;

            assertThat(rendered.split(java.util.regex.Pattern.quote(expected), -1).length - 1)
                    .as("%s carries one link", name).isEqualTo(1);
            assertThat(rendered).as("%s carries the token once", name)
                    .containsOnlyOnce("token=" + "A".repeat(43));
        }
    }

    @Test
    void aMissingPlaceholderFailsLoudlyRatherThanMailingABrace() {
        for (String key : List.of("name", "restaurant", "link", "expiry")) {
            Map<String, String> incomplete = values();
            incomplete.remove(key);

            assertThatThrownBy(() -> templates.render("staff-invite.txt", incomplete))
                    .as(key)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(key);
        }
    }

    @Test
    void theHtmlVariantEscapesAngleBracketsAmpersandsAndQuotesInARestaurantName() {
        Map<String, String> hostile = values();
        hostile.put("restaurant", "<script>alert(\"x\")</script> & 'Co'");

        String html = templates.render("staff-invite.html", hostile);

        assertThat(html).doesNotContain("<script>").doesNotContain("alert(\"x\")")
                .contains("&lt;script&gt;").contains("&amp;").contains("&quot;").contains("&#39;");
    }

    @Test
    void theTextVariantIsLeftExactlyAsTheSenderTypedIt() {
        Map<String, String> hostile = values();
        hostile.put("restaurant", "Smith & Sons <Casa>");

        String text = templates.render("staff-invite.txt", hostile);

        assertThat(text).contains("Smith & Sons <Casa>").doesNotContain("&amp;").doesNotContain("&lt;");
    }

    @Test
    void aMissingTemplateIsAStartupShapedFailureNotASilentEmptyMail() {
        assertThatThrownBy(() -> templates.render("no-such-template.txt", values()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("email/no-such-template.txt");
    }

    @Test
    void renderingIsRepeatableBecauseTheCachedTemplateIsNeverMutated() {
        String first = templates.render("staff-password-reset.txt", values());
        Map<String, String> other = values();
        other.put("name", "Ben Cruz");

        String second = templates.render("staff-password-reset.txt", other);

        assertThat(templates.render("staff-password-reset.txt", values())).isEqualTo(first);
        assertThat(second).contains("Ben Cruz").doesNotContain("Ana Reyes");
    }
}
