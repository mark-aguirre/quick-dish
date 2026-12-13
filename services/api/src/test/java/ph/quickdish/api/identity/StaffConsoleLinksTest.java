package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * The origin a credential mail points at is configuration, checked once at start-up. A caller who could choose
 * the host could put a phishing link in a mail the restaurant's own staff trust, so every unsafe value has to
 * stop the boot.
 */
class StaffConsoleLinksTest {

    private static final String TOKEN = "A".repeat(43);

    @Test
    void theTwoLinkShapesAreExactlyWhatThePagesRead() {
        StaffConsoleLinks links = new StaffConsoleLinks("https://app.quickdish.test");

        assertThat(links.inviteUrl("casa-verde", TOKEN))
                .isEqualTo("https://app.quickdish.test/invite?code=casa-verde&token=" + TOKEN);
        assertThat(links.passwordResetUrl("casa-verde", TOKEN))
                .isEqualTo("https://app.quickdish.test/reset-password?code=casa-verde&token=" + TOKEN);
    }

    @Test
    void aTrailingSlashNeverBecomesADoubleSlashInALink() {
        StaffConsoleLinks links = new StaffConsoleLinks("https://app.quickdish.test///");

        assertThat(links.inviteUrl("casa-verde", TOKEN)).isEqualTo(
                "https://app.quickdish.test/invite?code=casa-verde&token=" + TOKEN);
    }

    @Test
    void theSlugAndTokenAreUrlEncoded() {
        StaffConsoleLinks links = new StaffConsoleLinks(" https://app.quickdish.test ");

        assertThat(links.inviteUrl("casa verde&x=1", TOKEN))
                .isEqualTo("https://app.quickdish.test/invite?code=casa+verde%26x%3D1&token=" + TOKEN);
    }

    @Test
    void aMissingOriginStopsTheBootAndNamesTheVariable() {
        for (String blank : new String[] {null, "", "   "}) {
            assertThatThrownBy(() -> new StaffConsoleLinks(blank))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("QUICKDISH_STAFF_BASE_URL")
                    .hasMessageContaining("required");
        }
    }

    @Test
    void plainHttpIsOnlyEverAllowedForALocalDevelopmentHost() {
        assertThatCode(() -> new StaffConsoleLinks("http://localhost:3001")).doesNotThrowAnyException();
        assertThatCode(() -> new StaffConsoleLinks("http://127.0.0.1:3001")).doesNotThrowAnyException();
        assertThatThrownBy(() -> new StaffConsoleLinks("http://app.quickdish.test"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("QUICKDISH_STAFF_BASE_URL");
        assertThatThrownBy(() -> new StaffConsoleLinks("http://192.168.1.10:3001"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anOriginWithCredentialsAQueryAFragmentOrNoHostIsRefused() {
        for (String rejected : new String[] {
                "https://admin:secret@app.quickdish.test",
                "https://app.quickdish.test?next=/staff",
                "https://app.quickdish.test#token",
                "https://",
                "app.quickdish.test",
                "ftp://app.quickdish.test",
                "javascript:alert(1)",
                "not a url at all"}) {
            assertThatThrownBy(() -> new StaffConsoleLinks(rejected))
                    .as(rejected)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("QUICKDISH_STAFF_BASE_URL");
        }
    }

    @Test
    void theMessageNeverQuotesTheRejectedValue() {
        assertThatThrownBy(() -> new StaffConsoleLinks("https://admin:super-secret@app.quickdish.test"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("super-secret");
    }

    @Test
    void anOriginWithAPathPrefixIsKeptAsTheConsoleRoot() {
        StaffConsoleLinks links = new StaffConsoleLinks("https://quickdish.test/staff");

        assertThat(links.inviteUrl("casa-verde", TOKEN))
                .isEqualTo("https://quickdish.test/staff/invite?code=casa-verde&token=" + TOKEN);
    }
}
