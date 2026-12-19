package ph.quickdish.api.tenant;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One restaurant's Data Privacy Act program as a whole document: the three retention periods, the Data Protection
 * Officer contact its notice publishes, its National Privacy Commission registration number, and the instant from
 * which a statutory claim must carry an acknowledgement of that notice.
 *
 * <p>Every rule of the block lives here, so a refusal always names the field and the bound rather than depending on
 * which layer caught it first, and the same rules hold for the settings screen, for provisioning and for any later
 * writer. The bounds are stated again as check constraints in {@code V37}: a statutory minimum should not be
 * enforceable and editable by the same person, and a direct {@code update restaurants set ...} walks past a
 * service and does not walk past the database.
 *
 * @param claimEvidenceRetentionDays how long a granted claim's name and identification number are kept, counted
 *        from the end of the Manila year of submission. The floor of {@value #CLAIM_EVIDENCE_MIN_DAYS} days is the
 *        shortest period that cannot expire before the assessment window on that taxable year closes
 * @param consentRequiredFrom from when an absent consent block is a refusal rather than a pre-program claim
 */
public record PrivacyProgram(
        int claimEvidenceRetentionDays,
        int staffChangeRetentionDays,
        int dsrRecordRetentionDays,
        String dpoName,
        String dpoEmail,
        String dpoPhone,
        String npcRegistrationNumber,
        Instant consentRequiredFrom) {

    /** Five years: between the three-year assessment window and the ten-year preservation period. */
    public static final int CLAIM_EVIDENCE_DEFAULT_DAYS = 1825;

    /**
     * 1216 days, not three years. Retention runs from 1 January of the year after submission, and the assessment
     * window on that taxable year closes on 15 April of year + 4; that span is at most 1201 days, so 1095 would
     * destroy evidence the examiner can still ask for and 1216 clears it in every year.
     */
    public static final int CLAIM_EVIDENCE_MIN_DAYS = 1216;

    /** Ten years: the longest preservation period Philippine tax regulation asks for. */
    public static final int MAX_DAYS = 3650;

    public static final int STAFF_CHANGE_DEFAULT_DAYS = 1095;
    public static final int DSR_RECORD_DEFAULT_DAYS = 1095;

    /** One year, which is the shortest employment-record period an inspection would accept. */
    public static final int MIN_DAYS = 365;

    /** How far ahead the consent cutoff may be parked, so a gate cannot be put out of reach. */
    public static final Duration MAX_CONSENT_DELAY = Duration.ofDays(30);

    /** The stable slug a client branches on when a retention period, rather than the rest of the body, is wrong. */
    public static final String RETENTION_PERIOD_INVALID = "retention-period-invalid";

    private static final int DPO_NAME_MAX = 120;
    private static final int DPO_EMAIL_MAX = 254;
    private static final int DPO_PHONE_MAX = 32;
    private static final int NPC_NUMBER_MAX = 60;

    private static final Pattern EMAIL_SHAPE = Pattern.compile("[^@\\s]+@[^@\\s.]+(\\.[^@\\s.]+)+");

    public PrivacyProgram {
        Objects.requireNonNull(consentRequiredFrom, "consentRequiredFrom");
        requirePeriod("claimEvidenceRetentionDays", claimEvidenceRetentionDays, CLAIM_EVIDENCE_MIN_DAYS);
        requirePeriod("staffChangeRetentionDays", staffChangeRetentionDays, MIN_DAYS);
        requirePeriod("dsrRecordRetentionDays", dsrRecordRetentionDays, MIN_DAYS);
        dpoName = printable(dpoName, "dpoName", DPO_NAME_MAX);
        dpoEmail = email(dpoEmail);
        dpoPhone = printable(dpoPhone, "dpoPhone", DPO_PHONE_MAX);
        npcRegistrationNumber = printable(npcRegistrationNumber, "npcRegistrationNumber", NPC_NUMBER_MAX);
    }

    /**
     * Whether the notice can be published. It has to name somebody a data subject contacts, so a name and an
     * address are the two facts publication cannot do without; the phone number is optional.
     */
    public boolean dpoContactPresent() {
        return dpoName != null && dpoEmail != null;
    }

    /** How long claim evidence is kept, in whole years, which is what the notice states to a diner. */
    public int claimEvidenceRetentionYears() {
        return Math.max(1, Math.round(claimEvidenceRetentionDays / 365f));
    }

    /** The field name and both bounds, which is the whole of a retention refusal's message. */
    static void requirePeriod(String field, int days, int minimum) {
        if (days < minimum || days > MAX_DAYS) {
            throw new IllegalArgumentException(
                    "%s must be between %d and %d days.".formatted(field, minimum, MAX_DAYS));
        }
    }

    private static String printable(String value, String field, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > max || trimmed.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(
                    "%s must be at most %d characters without control characters.".formatted(field, max));
        }
        return trimmed;
    }

    /** The same normalisation {@code staff_users.email} has carried since {@code V1}: trimmed and lower-cased. */
    private static String email(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.strip().toLowerCase(java.util.Locale.ROOT);
        if (normalized.isEmpty()) {
            return null;
        }
        if (normalized.length() > DPO_EMAIL_MAX || !EMAIL_SHAPE.matcher(normalized).matches()) {
            throw new IllegalArgumentException("dpoEmail must be a valid email address.");
        }
        return normalized;
    }
}
