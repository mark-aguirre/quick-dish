package ph.quickdish.api.privacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.tenant.PrivacyPolicyStore.ControllerIdentity;
import ph.quickdish.api.tenant.PrivacyPolicyStore.DpoContact;

/** The shipped notice, rendered with one restaurant's facts. */
class PrivacyNoticeTest {

    @Test
    void theNoticeNamesTheRestaurantAsTheController() {
        PrivacyNotice.Document document = PrivacyNotice.render(published());

        assertThat(document.controllerName()).isEqualTo("Casa Verde");
        assertThat(paragraphs(document)).anyMatch(text -> text.contains("Casa Verde is the personal information "
                + "controller"));
    }

    @Test
    void theNoticeStatesTheRestaurantsOwnRetentionPeriodInYears() {
        PrivacyNotice.Document document = PrivacyNotice.render(published());

        assertThat(document.retentionYears()).isEqualTo(5);
        assertThat(paragraphs(document)).anyMatch(text -> text.contains("kept for 5 years"));
    }

    @Test
    void theNoticePublishesTheOfficerContactTheActRequires() {
        PrivacyNotice.Document document = PrivacyNotice.render(published());

        assertThat(document.dpo()).isEqualTo(new DpoContact("Ana Reyes", "dpo@casaverde.ph", "+639175551234"));
        assertThat(paragraphs(document))
                .anyMatch(text -> text.contains("Ana Reyes") && text.contains("dpo@casaverde.ph"));
    }

    @Test
    void anUnpublishedNoticeStillRendersAndTellsTheDinerToAskStaff() {
        // The whole of D10: a restaurant that has not pressed the button has a compliance defect, and making the
        // diner pay for it would deny a statutory discount to the exact people this notice is about.
        PrivacyNotice.Document document = PrivacyNotice.render(unpublished());

        assertThat(document.dpo()).isNull();
        assertThat(document.sections()).isNotEmpty();
        assertThat(paragraphs(document)).anyMatch(text -> text.contains("Ask our staff"));
    }

    @Test
    void everyRenderingReportsTheVersionAConsentRecordNames() {
        assertThat(PrivacyNotice.render(published()).noticeVersion()).isEqualTo(PrivacyNotice.VERSION);
        assertThat(PrivacyNotice.render(unpublished()).noticeVersion()).isEqualTo(PrivacyNotice.VERSION);
        // The version is stored in a column that accepts only this shape, in code and in V37 alike.
        assertThat(PrivacyNotice.VERSION).matches("[A-Z0-9_.]{1,40}");
    }

    @Test
    void theNoticeCarriesNoMarkupAtAll() {
        // It is rendered as headings and paragraphs by two apps and printed by a third; a stray tag would be
        // escaped text in one of them and a hole in another.
        assertThat(paragraphs(PrivacyNotice.render(published())))
                .allSatisfy(text -> assertThat(text).doesNotContain("<").doesNotContain("&"));
    }

    @Test
    void theNoticeTellsTheDinerThatARefusedDeletionComesWithADate() {
        // A lawful refusal that does not say when the data goes is indistinguishable from "no", so the notice
        // promises the date before anybody has to ask for it.
        assertThat(paragraphs(PrivacyNotice.render(published())))
                .anyMatch(text -> text.contains("lawfully refused") && text.contains("date"));
    }

    private static java.util.List<String> paragraphs(PrivacyNotice.Document document) {
        return document.sections().stream().flatMap(section -> section.paragraphs().stream()).toList();
    }

    private static ControllerIdentity published() {
        return new ControllerIdentity("Casa Verde",
                new DpoContact("Ana Reyes", "dpo@casaverde.ph", "+639175551234"), 1825, 5,
                PrivacyNotice.VERSION, Instant.parse("2026-01-05T02:00:00Z"));
    }

    private static ControllerIdentity unpublished() {
        return new ControllerIdentity("Casa Verde", null, 1825, 5, null, null);
    }
}
