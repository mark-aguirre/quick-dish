package ph.quickdish.api.privacy;

import java.util.List;
import java.util.Objects;
import ph.quickdish.api.tenant.PrivacyPolicyStore.ControllerIdentity;
import ph.quickdish.api.tenant.PrivacyPolicyStore.DpoContact;

/**
 * The privacy notice QuickDish ships, as one product-wide versioned document rendered with each restaurant's own
 * name, officer contact and retention period.
 *
 * <p>An administrator <em>publishes</em> it rather than writing it, for one reason: a notice has to be legally
 * reviewed, and a review of one document is possible where a review of one document per tenant is not. The facts
 * that genuinely differ per restaurant are exactly the ones the Act and NPC Advisory 2017-01 require to be
 * published anyway — who the controller is and how to reach their Data Protection Officer — so those are the
 * interpolation points and there are no others. A versioned constant also means the version a consent record names
 * can always be rendered again from a build.
 *
 * <p>There is no markup anywhere in it: a heading and the paragraphs under it, which is the whole of the shape.
 */
public final class PrivacyNotice {

    /**
     * The version of the text below. It is recorded on every consent, so it changes only when the words change,
     * and the pattern is the one {@code claim_consents.notice_version} enforces.
     */
    public static final String VERSION = "QUICKDISH_PRIVACY_NOTICE_1.0";

    /** What the diner is told when the restaurant has designated no officer; never a refusal to collect. */
    private static final String NO_DPO = "Ask our staff at the counter, who will put you in touch with the "
            + "person responsible for personal data at this restaurant.";

    private PrivacyNotice() {
    }

    /** One section of the notice: a heading, and the paragraphs under it. */
    public record Section(String heading, List<String> paragraphs) {
        public Section {
            paragraphs = List.copyOf(paragraphs);
        }
    }

    /** The notice as a diner reads it, with this restaurant's facts already in it. */
    public record Document(String noticeVersion, String controllerName, int retentionYears, DpoContact dpo,
            List<Section> sections) {
        public Document {
            sections = List.copyOf(sections);
        }
    }

    /**
     * Renders the notice for one restaurant. An unpublished notice renders exactly the same text with the
     * "ask our staff" fallback in place of the officer block: refusing a Senior Citizen or PWD discount because
     * the restaurant has not pressed a button would deny a statutory entitlement to the exact people this notice
     * is about, so the unpublished state is the restaurant's compliance defect and the console's warning, never
     * the diner's problem.
     */
    public static Document render(ControllerIdentity controller) {
        Objects.requireNonNull(controller, "controller");
        String name = controller.restaurantName();
        int years = controller.claimEvidenceRetentionYears();
        DpoContact dpo = controller.dpo();
        return new Document(VERSION, name, years, dpo, List.of(
                new Section("Who is responsible for your data", List.of(
                        ("%s is the personal information controller for everything described here. QuickDish "
                                + "provides the ordering system %s uses and processes this data only on its "
                                + "instructions.").formatted(name, name),
                        dpo == null ? NO_DPO : contactLine(dpo))),
                new Section("What we collect, and when", List.of(
                        "Ordering a meal stores no personal data about you. We keep what you ordered, what it "
                                + "cost and which table it was for, and nothing that identifies you.",
                        ("The one exception is a Senior Citizen or Person with Disability discount. To grant it, "
                                + "%s has to check your card, so we record the full name and the identification "
                                + "number on it.").formatted(name))),
                new Section("Why we need it", List.of(
                        "Republic Act 9994 and Republic Act 10754 entitle you to the discount and require the "
                                + "restaurant to keep a record of each one it grants. The name and the number are "
                                + "what show that the discount was granted to the person entitled to it.",
                        "We use them for nothing else. They are not used for marketing, they are not profiled, "
                                + "and no automated decision is made about you.")),
                new Section("Our lawful basis", List.of(
                        "Your consent, which you give at the counter or on your own phone before the discount is "
                                + "applied, together with the restaurant's legal obligation under tax law to keep "
                                + "the record of a discount it has claimed.")),
                new Section("Who we share it with", List.of(
                        "Nobody. The name and the identification number are not shared with any other company.",
                        "They are disclosed only if the Bureau of Internal Revenue, the National Privacy "
                                + "Commission or a court lawfully requires it.")),
                new Section("How it is protected", List.of(
                        "The name and the identification number are encrypted before they are stored and can be "
                                + "read back only by staff this restaurant has authorised. The receipt you are "
                                + "handed carries neither of them.")),
                new Section("How long we keep it", List.of(
                        ("The full name and identification number are kept for %d years after the end of the year "
                                + "you claimed in, which is the period tax law requires the record for, and are "
                                + "then destroyed automatically.").formatted(years),
                        "The sale itself — what was ordered, the discount granted and the last four digits of the "
                                + "card number — is kept as part of the restaurant's tax records and is not "
                                + "deleted. It does not identify you.")),
                new Section("Your rights", List.of(
                        "You may ask what we hold about you, ask us to correct it, ask us to delete it, object to "
                                + "how it is used, and complain to the National Privacy Commission.",
                        "A request to delete may be lawfully refused while tax law still requires the record. If "
                                + "it is, we will tell you the date the data is destroyed automatically.")),
                new Section("How to exercise them", List.of(
                        ("Ask any member of staff at %s. We will record your request, check that you are the "
                                + "person it is about, and answer it within fifteen days.").formatted(name),
                        "Bring the same card you claimed with: we have to be sure we are answering the person the "
                                + "data is about, and answering the wrong person would itself be a breach."))));
    }

    private static String contactLine(DpoContact dpo) {
        String contact = "Data Protection Officer: %s, %s".formatted(dpo.name(), dpo.email());
        return dpo.phone() == null ? contact + "." : contact + ", " + dpo.phone() + ".";
    }
}
