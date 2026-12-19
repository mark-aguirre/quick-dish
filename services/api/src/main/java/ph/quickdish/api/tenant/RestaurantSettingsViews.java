package ph.quickdish.api.tenant;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * What a restaurant administrator reads back. No view carries a secret, a storage key, a credential, a provider
 * identifier or any restaurant id: the logo is named by its image id, which the console turns into a same-origin
 * URL with the staff product-image route it already uses for dish photos.
 */
public final class RestaurantSettingsViews {

    private RestaurantSettingsViews() {
    }

    /**
     * @param slug read-only; changing it would break every printed QR code
     * @param orderingMode the payment model in force, which is pay-per-order until an administrator switches it
     * @param openNow informational only, computed from the published hours. Hours never stop ordering.
     * @param serviceChargeRateBasisPoints the dine-in service charge added to every new order, in basis points.
     *        Zero means the restaurant charges none, which is how every restaurant reads until one is set
     */
    public record SettingsView(
            String name,
            String slug,
            OrderingMode orderingMode,
            UUID logoImageId,
            List<OpeningHourView> openingHours,
            String timeZone,
            boolean openNow,
            PaymentMethodsView paymentMethods,
            OrderingStateView ordering,
            int serviceChargeRateBasisPoints,
            TaxSettingsView tax,
            PrivacySettingsView privacy,
            Instant updatedAt) {
    }

    /**
     * The Data Privacy Act program as it now stands. It carries no requester contact and no claimant name: this is
     * a screen about a policy, not a screen about people.
     *
     * @param noticeVersion the version this restaurant published, and null when it has published none, which the
     *        console shows as a warning rather than as a reason to stop collecting
     * @param claimsWithoutConsentCount how many claims are held with no consent record, which is the size of the
     *        pre-program history. Nothing was backfilled: nobody was asked, and recording that they were would be
     *        an invention
     * @param auditTrailRetention stated rather than configured, because no code deletes an audit row
     */
    public record PrivacySettingsView(
            int claimEvidenceRetentionDays,
            int staffChangeRetentionDays,
            int dsrRecordRetentionDays,
            PrivacyDpoView dpo,
            String npcRegistrationNumber,
            Instant consentRequiredFrom,
            String noticeVersion,
            Instant noticePublishedAt,
            long claimsWithoutConsentCount,
            long claimsWithPurgedEvidenceCount,
            String auditTrailRetention) {
    }

    /** The Data Protection Officer the notice publishes, or null when the restaurant designated none. */
    public record PrivacyDpoView(String name, String email, String phone) {
    }

    /**
     * The tax identity as it now stands. It is always populated, so a client round-trips it into the replace
     * unchanged, and the TIN is rendered {@code NNN-NNN-NNN} from the digits stored.
     *
     * @param registeredName never null: a restaurant that entered none reads back its display name, the same
     *        fallback a receipt prints, so the document the GET returns is one the replace accepts
     * @param official true only once permit information is entered; false heads every receipt
     *        "System-generated receipt" and claims no BIR accreditation of the format
     */
    public record TaxSettingsView(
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
            long invoiceSeriesStart,
            Long invoiceSeriesEnd,
            boolean invoiceSeriesLocked,
            boolean invoiceSeriesExhausted,
            boolean official) {

        /**
         * @param lastSequenceNumber the last receipt number this restaurant has allocated, or null when it has
         *        issued none. It is what locks the series range and what says whether the range is used up
         */
        static TaxSettingsView of(TaxSettings tax, String displayName, Long lastSequenceNumber) {
            String registered = tax.registeredName();
            return new TaxSettingsView(tax.vatRegistration(),
                    registered == null || registered.isBlank() ? displayName : registered, tax.formattedTin(),
                    tax.businessAddress(), tax.branchCode(), tax.birPermit(), tax.invoiceSeries(),
                    tax.birPermitNumber(), tax.birPermitIssuedOn(), tax.birPermitValidUntil(), tax.birMin(),
                    tax.birSerialNumber(), tax.birAccreditationNumber(), tax.invoiceSeriesPrefix(),
                    tax.invoiceSeriesStart(), tax.invoiceSeriesEnd(), lastSequenceNumber != null,
                    lastSequenceNumber != null && tax.exhaustedAt(lastSequenceNumber), tax.official());
        }
    }

    public record OpeningHourView(int dayOfWeek, String opensAt, String closesAt) {
    }

    /**
     * @param supported what this restaurant's PayMongo setup enables; empty when no credentials are stored yet
     * @param selected the restaurant's own choice, or null for "follow the setup"
     * @param effective what checkout will actually offer
     */
    public record PaymentMethodsView(List<String> supported, List<String> selected, List<String> effective) {
    }

    public record OrderingStateView(boolean acceptingOrders, Instant pausedAt, String note, Instant updatedAt) {

        static OrderingStateView of(OrderingState state) {
            return new OrderingStateView(state.acceptingOrders(), state.pausedAt(), state.note(),
                    state.updatedAt());
        }
    }
}
