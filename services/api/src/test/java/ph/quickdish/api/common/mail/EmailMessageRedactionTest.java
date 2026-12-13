package ph.quickdish.api.common.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * A message body carries a single-use credential link, so printing one must not print the link. These are the
 * assertions that keep an accidental {@code log.info("{}", message)} from becoming a credential leak.
 */
class EmailMessageRedactionTest {

    private static final String TOKEN = "A".repeat(43);
    private static final String LINK = "https://app.quickdish.test/invite?code=casa-verde&token=" + TOKEN;
    private static final String SUBJECT = "Set up your QuickDish account for Casa Verde";
    private static final String TEXT = "Hi Ana,\nSet your password here:\n" + LINK + "\n";
    private static final String HTML = "<p><a href=\"" + LINK + "\">Set your password</a></p>";

    private static EmailMessage message() {
        return new EmailMessage("ana@casa-verde.test", SUBJECT, TEXT, HTML, EmailKind.STAFF_INVITE);
    }

    @Test
    void toStringCarriesTheKindAndAMaskedRecipientAndNothingElse() {
        String printed = message().toString();

        assertThat(printed).contains("STAFF_INVITE").contains("a***@casa-verde.test");
        assertThat(printed).doesNotContain(SUBJECT).doesNotContain(TOKEN).doesNotContain(LINK)
                .doesNotContain("Set your password").doesNotContain("ana@casa-verde.test");
        assertThat(printed).contains("subject=<redacted>").contains("body=<redacted>");
    }

    @Test
    void theRequestedEventIsAsQuietAsTheMessageInsideIt() {
        String printed = new EmailRequestedEvent(message()).toString();

        assertThat(printed).contains("STAFF_INVITE").contains("a***@casa-verde.test");
        assertThat(printed).doesNotContain(TOKEN).doesNotContain(SUBJECT).doesNotContain("ana@casa-verde.test");
    }

    @Test
    void maskingKeepsTheDomainAndOneCharacterOfTheLocalPart() {
        assertThat(EmailMessage.mask("ana@casa-verde.test")).isEqualTo("a***@casa-verde.test");
        assertThat(EmailMessage.mask("a@b.test")).isEqualTo("a***@b.test");
        assertThat(EmailMessage.mask("no-at-sign")).isEqualTo("n***");
        assertThat(EmailMessage.mask("@leading.test")).isEqualTo("@***");
        assertThat(EmailMessage.mask("")).isEqualTo("***");
        assertThat(EmailMessage.mask(null)).isEqualTo("***");
    }

    @Test
    void aMessageWithoutARecipientSubjectOrTextBodyIsNotRepresentable() {
        assertThatThrownBy(() -> new EmailMessage("  ", SUBJECT, TEXT, HTML, EmailKind.STAFF_INVITE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EmailMessage("ana@casa.test", " ", TEXT, HTML, EmailKind.STAFF_INVITE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EmailMessage("ana@casa.test", SUBJECT, "", HTML, EmailKind.STAFF_INVITE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EmailMessage("ana@casa.test", SUBJECT, TEXT, null, EmailKind.STAFF_INVITE))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new EmailMessage("ana@casa.test", SUBJECT, TEXT, HTML, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new EmailRequestedEvent(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void theKindSetStaysSmallEnoughToBeAMetricDimension() {
        assertThat(EmailKind.values()).containsExactly(EmailKind.STAFF_INVITE, EmailKind.STAFF_PASSWORD_RESET);
    }
}
