package ph.quickdish.api.tenant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.discount.ServiceCharge;

/**
 * What a restaurant administrator may send. Shape and bounds are checked here by bean validation; the rules that
 * span rows (at most two windows a day, no overlap, the payment methods the PayMongo setup supports, the logo
 * belonging to this restaurant) are checked by {@link RestaurantSettingsService}, which sees the whole document.
 */
public final class RestaurantSettingsRequests {

    private RestaurantSettingsRequests() {
    }

    /**
     * A whole-document replace of the editable settings. The accepting-orders switch is deliberately absent: it has
     * its own pause and resume operations, so saving a stale form cannot resume ordering someone else paused.
     *
     * @param name the display name diners see
     * @param logoImageId an image this restaurant uploaded, or null to clear the logo
     * @param openingHours every published window; an empty list publishes none
     * @param paymentMethods the methods to offer at checkout, or null to follow the PayMongo setup
     * @param orderingMode which payment model to run. It is the one field this replace does not replace: absent or
     *        null leaves the stored mode unchanged, because reading an absent value as {@code PAY_PER_ORDER} would
     *        let an older client or a partial form return a restaurant to pay-per-order by omission and strand
     *        every tab that is open. The dangerous transition can only be made by naming it
     * @param serviceChargeRateBasisPoints the dine-in service charge to add to every new order, in basis points.
     *        Absent or null switches it off, which is what a whole-document replace means. The bounds are checked
     *        here so a rate outside them is a plain bad request, and again in {@link ServiceCharge} so no other
     *        writer can get past them
     * @param tax the whole tax identity. It is required because the document replaces: exempting one object would
     *        leave the TIN, the permit and the invoice series unclearable
     * @param privacy the whole privacy program, or null to leave it exactly as it stands. Unlike the tax block it
     *        is optional, because it arrived after the clients that send this document and an older console
     *        omitting it must not reset three retention periods and clear a published officer contact by omission
     */
    public record SettingsRequest(
            @NotBlank @Size(max = 120) String name,
            OrderingMode orderingMode,
            UUID logoImageId,
            @NotNull @Size(max = OpeningHours.MAX_WINDOWS) List<@Valid OpeningHourRequest> openingHours,
            @Size(min = 1, max = 4) List<@NotBlank String> paymentMethods,
            @Min(0) @Max(ServiceCharge.MAX_RATE_BASIS_POINTS) Integer serviceChargeRateBasisPoints,
            @NotNull TaxSettingsRequest tax,
            PrivacySettingsRequest privacy) {

        /** Compatibility constructor for the clients and tests that predate the privacy program. */
        public SettingsRequest(String name, OrderingMode orderingMode, UUID logoImageId,
                List<OpeningHourRequest> openingHours, List<String> paymentMethods,
                Integer serviceChargeRateBasisPoints, TaxSettingsRequest tax) {
            this(name, orderingMode, logoImageId, openingHours, paymentMethods, serviceChargeRateBasisPoints, tax,
                    null);
        }
    }

    /**
     * The restaurant's Data Privacy Act program, as a whole document inside the settings replace. Changing it
     * requires {@code PRIVACY_WRITE}.
     *
     * <p>It carries no bean-validation annotation of its own for the same reason the tax block carries none: every
     * rule — the three periods and their floors, the officer's name, address and phone, the registration number
     * and how far ahead the consent cutoff may be set — lives in {@link PrivacyProgram}, so a refusal always names
     * the field and the bound rather than depending on which layer caught it first.
     *
     * @param consentRequiredFrom absent or null leaves the stored cutoff unchanged, because moving the gate is a
     *        deliberate act and not something a round-tripped form should do by omission
     */
    public record PrivacySettingsRequest(
            Integer claimEvidenceRetentionDays,
            Integer staffChangeRetentionDays,
            Integer dsrRecordRetentionDays,
            String dpoName,
            String dpoEmail,
            String dpoPhone,
            String npcRegistrationNumber,
            java.time.Instant consentRequiredFrom) {
    }

    /**
     * The restaurant's tax identity as the BIR Certificate of Registration states it.
     *
     * <p>It deliberately carries no bean-validation annotation of its own. Every rule of this block — the two
     * registrations, the name, the written forms of a TIN and its reduction to nine or twelve digits, the branch
     * code and the three free-text fields — lives in {@link TaxSettings}, so a refusal always answers
     * {@code tax-settings-invalid} rather than a generic bad request that depends on which layer caught it first.
     *
     * @param tin nine digits, or twelve with the branch suffix, written with dashes, spaces or neither; an
     *        explicit null clears it, as it does for every other optional field here
     */
    public record TaxSettingsRequest(
            VatRegistration vatRegistration,
            String registeredName,
            String tin,
            String businessAddress,
            String branchCode,
            String birPermit,
            String invoiceSeries,
            String birPermitNumber,
            LocalDate birPermitIssuedOn,
            LocalDate birPermitValidUntil,
            String birMin,
            String birSerialNumber,
            String birAccreditationNumber,
            String invoiceSeriesPrefix,
            Long invoiceSeriesStart,
            Long invoiceSeriesEnd) {
    }

    /**
     * One opening window in local Asia/Manila clock time.
     *
     * @param dayOfWeek ISO-8601 day of the week, 1 is Monday
     * @param opensAt {@code HH:MM} from 00:00 to 23:59
     * @param closesAt {@code HH:MM}, or {@code 24:00} for midnight at the end of the day
     */
    public record OpeningHourRequest(
            @NotNull @Min(1) @Max(7) Integer dayOfWeek,
            @NotBlank @Pattern(regexp = "^(2[0-3]|[01][0-9]):[0-5][0-9]$",
                    message = "must be HH:MM between 00:00 and 23:59") String opensAt,
            @NotBlank @Pattern(regexp = "^((2[0-3]|[01][0-9]):[0-5][0-9]|24:00)$",
                    message = "must be HH:MM between 00:00 and 24:00") String closesAt) {
    }

    /** @param note the message diners see instead of the default one; blank is treated as none */
    public record PauseRequest(@Size(max = Restaurant.PAUSE_NOTE_MAX) String note) {
    }
}
