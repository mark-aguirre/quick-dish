package ph.quickdish.api.tenant;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.catalog.ProductImageService;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.discount.ClaimEvidenceCustody;
import ph.quickdish.api.discount.ServiceCharge;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.identity.StaffPermission;
import ph.quickdish.api.identity.StaffPermissions;
import ph.quickdish.api.receipt.ReceiptNumberLedger;
import ph.quickdish.api.tab.TabQuery;
import ph.quickdish.api.tab.TabRules;
import ph.quickdish.api.tenant.RestaurantSettingsRequests.OpeningHourRequest;
import ph.quickdish.api.tenant.RestaurantSettingsRequests.PrivacySettingsRequest;
import ph.quickdish.api.tenant.RestaurantSettingsRequests.SettingsRequest;
import ph.quickdish.api.tenant.RestaurantSettingsRequests.TaxSettingsRequest;
import ph.quickdish.api.tenant.RestaurantSettingsViews.OpeningHourView;
import ph.quickdish.api.tenant.RestaurantSettingsViews.OrderingStateView;
import ph.quickdish.api.tenant.RestaurantSettingsViews.PaymentMethodsView;
import ph.quickdish.api.tenant.RestaurantSettingsViews.PrivacyDpoView;
import ph.quickdish.api.tenant.RestaurantSettingsViews.PrivacySettingsView;
import ph.quickdish.api.tenant.RestaurantSettingsViews.SettingsView;
import ph.quickdish.api.tenant.RestaurantSettingsViews.TaxSettingsView;

/**
 * A restaurant's self-service settings: its profile, its published opening hours, the payment methods it offers
 * within its PayMongo setup, and the accepting-orders switch. Every operation works on the tenant bound to the
 * current request and nothing else, so one restaurant can never read or change another's settings.
 *
 * <p>A save is a whole-document replace with last-write-wins. It takes an exclusive lock on the restaurant row
 * first, so two administrators saving at once cannot interleave their opening-hour rows, and the pause switch is
 * deliberately not part of the document: a form loaded ten minutes ago can never resume ordering someone else
 * paused. Pausing and resuming are their own idempotent operations.
 */
@Service
public class RestaurantSettingsService {

    private static final Logger LOG = LoggerFactory.getLogger(RestaurantSettingsService.class);
    private static final String NOT_FOUND_DETAIL = "The requested resource was not found.";
    private static final String LOGO_DETAIL =
            "logoImageId does not refer to an image uploaded by this restaurant.";
    private static final String METHODS_UNSUPPORTED_DETAIL =
            "Choose only payment methods your PayMongo setup supports.";
    private static final String METHODS_NOT_READY_DETAIL =
            "Your PayMongo setup isn't ready yet. Ask QuickDish support to finish it.";
    private static final String CONCURRENT_CHANGE_DETAIL =
            "The settings changed while you were saving. Reload and try again.";
    /** The stable slug a client branches on when the tax block, rather than the rest of the document, is wrong. */
    private static final String TAX_SETTINGS_INVALID = "tax-settings-invalid";
    /** The slug for the one tax change a restaurant that has issued receipts can no longer make. */
    private static final String INVOICE_SERIES_LOCKED = "invoice-series-locked";

    /** How many table names a mode-change refusal lists before it stops naming them. */
    private static final int OPEN_TAB_NAMES = 5;

    /**
     * How long the audit trail is kept, stated rather than configured. No code deletes an audit row: the trail is
     * the first thing an examination reads, and a purge path for it is a deliberate, audited migration rather than
     * a setting a screen can move.
     */
    private static final String AUDIT_TRAIL_RETENTION = "10 years";

    private final RestaurantRepository restaurants;
    private final OpeningHourRepository openingHours;
    private final PaymentCredentialService credentials;
    private final ProductImageService images;
    private final TabQuery tabs;
    private final ReceiptNumberLedger receiptNumbers;
    private final ClaimEvidenceCustody claimEvidence;
    private final AuditTrail audit;
    private final Clock clock;
    private final String configuredPaymentEnvironment;

    RestaurantSettingsService(RestaurantRepository restaurants, OpeningHourRepository openingHours,
            PaymentCredentialService credentials, ProductImageService images, TabQuery tabs,
            ReceiptNumberLedger receiptNumbers, ClaimEvidenceCustody claimEvidence, AuditTrail audit, Clock clock,
            @Value("${quickdish.payment.environment:}") String configuredPaymentEnvironment) {
        this.restaurants = restaurants;
        this.openingHours = openingHours;
        this.credentials = credentials;
        this.images = images;
        this.tabs = tabs;
        this.receiptNumbers = receiptNumbers;
        this.claimEvidence = claimEvidence;
        this.audit = audit;
        this.clock = clock;
        this.configuredPaymentEnvironment = configuredPaymentEnvironment;
    }

    /** @throws ApiProblemException 404 when the tenant row is gone while its access token is still valid */
    @PreAuthorize("hasAuthority('PERM_SETTINGS_READ')")
    @Transactional(readOnly = true)
    public SettingsView read() {
        TenantId tenant = TenantContext.requireTenantId();
        Restaurant restaurant = restaurants.findById(tenant.value()).orElseThrow(this::tenantMissing);
        return view(restaurant, windowsOf(tenant));
    }

    /**
     * Replaces the editable settings.
     *
     * @throws ApiProblemException 400 for an invalid name, an unknown or foreign logo image, payment methods the
     *         PayMongo setup does not support, opening hours that overlap, exceed two a day or close before they
     *         open, or a tax identity that fails its format rules ({@code tax-settings-invalid}); 404 when the
     *         tenant row is gone; 409 when the logo image was released while the save ran
     */
    @PreAuthorize("hasAuthority('PERM_SETTINGS_WRITE')")
    @Transactional
    public SettingsView replace(SettingsRequest request) {
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        Restaurant restaurant = restaurants.findWithWriteLockById(tenant.value()).orElseThrow(this::tenantMissing);

        List<OpeningHours.Window> windows = windowsOf(request.openingHours());
        // Before any field is written and under the lock this transaction already holds, so the check is exact
        // rather than advisory: a tab cannot be opened between the refusal and the save.
        requireModeChangeAllowed(tenant, restaurant.getOrderingMode(), request.orderingMode());
        try {
            restaurant.rename(request.name());
        } catch (IllegalArgumentException e) {
            throw invalid("Enter a restaurant name of 1 to 120 characters without control characters.");
        }
        restaurant.setOrderingMode(request.orderingMode());
        restaurant.setLogoImageId(requireOwnedLogo(tenant, request.logoImageId()));
        restaurant.selectPaymentMethods(requireSupportedMethods(tenant, request.paymentMethods()));
        try {
            restaurant.setServiceChargeRateBp(ServiceCharge.requireRate(request.serviceChargeRateBasisPoints()));
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
        VatRegistration previousRegistration = restaurant.getVatRegistration();
        TaxSettings previousTax = restaurant.taxSettings();
        TaxSettings nextTax = taxSettings(request.tax());
        // The tax identity is what every receipt in the restaurant is printed under, so it is its own permission
        // inside this one body and can never be reached by a manager override. It is checked only when the block
        // actually changes, so a save that leaves it alone needs nothing extra.
        boolean taxChanged = !nextTax.equals(previousTax);
        if (taxChanged && !StaffPermissions.holds(CurrentStaff.current().roles(),
                StaffPermission.SETTINGS_TAX_WRITE)) {
            LOG.info("Settings save refused: the tax identity may only be changed by an administrator");
            throw new ApiProblemException(HttpStatus.FORBIDDEN, "Your account can't change the tax identity.");
        }
        requireSeriesRangeMovable(tenant, previousTax, nextTax);
        restaurant.replaceTaxSettings(nextTax);

        // The privacy program is its own permission inside this one body, for the reason the tax identity is: the
        // three retention periods decide when a person's data is destroyed, and the officer contact is what the
        // published notice tells a data subject to write to. It is checked only when the block actually changes,
        // so a save that leaves it alone needs nothing extra, and an absent block leaves it exactly as it stands.
        PrivacyProgram previousPrivacy = restaurant.privacyProgram();
        PrivacyProgram nextPrivacy = privacyProgram(previousPrivacy, request.privacy(), clock.instant());
        boolean privacyChanged = !nextPrivacy.equals(previousPrivacy);
        if (privacyChanged && !StaffPermissions.holds(CurrentStaff.current().roles(),
                StaffPermission.PRIVACY_WRITE)) {
            LOG.info("Settings save refused: the privacy program may only be changed by an administrator");
            throw new ApiProblemException(HttpStatus.FORBIDDEN, "Your account can't change the privacy program.");
        }
        restaurant.replacePrivacyProgram(nextPrivacy);

        openingHours.deleteByRestaurantId(tenant.value());
        for (OpeningHours.Window window : windows) {
            openingHours.save(OpeningHour.create(tenant, window));
        }
        try {
            restaurants.saveAndFlush(restaurant);
        } catch (DataIntegrityViolationException e) {
            // The only way this fires is a logo image released between the ownership check and the write.
            LOG.info("Settings save refused: the restaurant changed while it was being saved");
            throw new ApiProblemException(HttpStatus.CONFLICT, CONCURRENT_CHANGE_DETAIL);
        }
        LOG.info("Restaurant settings saved openingWindows={} logo={} paymentMethods={} "
                        + "serviceChargeRateBasisPoints={}", windows.size(),
                restaurant.getLogoImageId() != null, restaurant.selectedPaymentMethods().map(List::size).orElse(0),
                restaurant.getServiceChargeRateBp());
        if (previousRegistration != restaurant.getVatRegistration()) {
            // It changes how every later order is priced, so it is an audited event. The TIN never appears here:
            // it is business-registry data with no place in a log.
            LOG.info("VAT registration changed from={} to={}", previousRegistration,
                    restaurant.getVatRegistration());
        }
        // Section names, never values: a settings row says the service charge changed, and the settings screen
        // says what to. The tax identity gets its own row, because it is the one block with its own permission.
        audit.record(AuditEvent.SETTINGS_UPDATED, tenant.value(), restaurant.getName(),
                AuditDetails.of(AuditEvent.SETTINGS_UPDATED)
                        .names("changedSections", List.of("profile", "openingHours", "paymentMethods",
                                "serviceCharge"))
                        .build());
        if (taxChanged) {
            audit.record(AuditEvent.TAX_IDENTITY_UPDATED, tenant.value(), restaurant.getName(),
                    AuditDetails.of(AuditEvent.TAX_IDENTITY_UPDATED)
                            .names("changedFields", AuditDetails.changedFieldNames(previousTax, nextTax))
                            .build());
            recordPermitAndSeriesChanges(tenant, restaurant.getName(), previousTax, nextTax);
        }
        if (privacyChanged) {
            // Field names and the three periods themselves, because the periods are the policy: "which fields
            // changed" cannot answer the question an audit asks, which is how long this restaurant now keeps a
            // person's identification. No contact and no registration number appears here.
            audit.record(AuditEvent.RETENTION_POLICY_CHANGED, tenant.value(), restaurant.getName(),
                    AuditDetails.of(AuditEvent.RETENTION_POLICY_CHANGED)
                            .names("changedFields", AuditDetails.changedFieldNames(previousPrivacy, nextPrivacy))
                            .number("claimEvidenceDays", nextPrivacy.claimEvidenceRetentionDays())
                            .number("staffChangeDays", nextPrivacy.staffChangeRetentionDays())
                            .number("dsrRecordDays", nextPrivacy.dsrRecordRetentionDays())
                            .build());
            LOG.info("The privacy retention policy changed claimEvidenceDays={} staffChangeDays={} "
                            + "dsrRecordDays={}", nextPrivacy.claimEvidenceRetentionDays(),
                    nextPrivacy.staffChangeRetentionDays(), nextPrivacy.dsrRecordRetentionDays());
        }
        return view(restaurant, windows);
    }

    /**
     * Normalises the privacy block before anything is written. An absent block leaves every field exactly as it
     * stands: it arrived after the clients that send this document, and an older console omitting it must not
     * reset three retention periods and clear a published officer contact by omission.
     *
     * @throws ApiProblemException 400 {@code retention-period-invalid} for a period outside its bounds, naming the
     *         field and both bounds; 400 for a contact field that fails its own format rule
     */
    private static PrivacyProgram privacyProgram(PrivacyProgram stored, PrivacySettingsRequest request,
            Instant now) {
        if (request == null) {
            return stored;
        }
        Instant cutoff = request.consentRequiredFrom() == null
                ? stored.consentRequiredFrom() : request.consentRequiredFrom();
        if (cutoff.isAfter(now.plus(PrivacyProgram.MAX_CONSENT_DELAY))) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST,
                    "consentRequiredFrom must be at most 30 days in the future.");
        }
        try {
            return new PrivacyProgram(
                    orStored(request.claimEvidenceRetentionDays(), stored.claimEvidenceRetentionDays()),
                    orStored(request.staffChangeRetentionDays(), stored.staffChangeRetentionDays()),
                    orStored(request.dsrRecordRetentionDays(), stored.dsrRecordRetentionDays()),
                    request.dpoName(), request.dpoEmail(), request.dpoPhone(),
                    request.npcRegistrationNumber(), cutoff);
        } catch (IllegalArgumentException e) {
            LOG.debug("The privacy block was refused: it failed its own bounds");
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, e.getMessage(),
                    PrivacyProgram.RETENTION_PERIOD_INVALID);
        }
    }

    /** An omitted period keeps the one in force: a period is a policy, not a form field to be blanked. */
    private static int orStored(Integer requested, int stored) {
        return requested == null ? stored : requested;
    }

    /**
     * Stops new orders. Idempotent: a repeated pause keeps the original {@code pausedAt} and only takes the latest
     * note.
     *
     * @throws ApiProblemException 400 when the note is too long or contains control characters; 404 when the tenant
     *         row is gone
     */
    @PreAuthorize("hasAuthority('PERM_ORDERING_PAUSE')")
    @Transactional
    public OrderingStateView pause(String note) {
        TenantId tenant = TenantContext.requireTenantId();
        Restaurant restaurant = restaurants.findWithWriteLockById(tenant.value()).orElseThrow(this::tenantMissing);
        String message = normalizedNote(note);
        restaurant.pauseOrdering(message, clock.instant());
        OrderingState state = restaurants.saveAndFlush(restaurant).orderingState();
        audit.record(AuditEvent.ORDERING_PAUSED, tenant.value(), restaurant.getName(), AuditDetails.NONE);
        LOG.info("Ordering paused noteLength={}", message == null ? 0 : message.length());
        return OrderingStateView.of(state);
    }

    /**
     * Takes new orders again. Idempotent.
     *
     * @throws ApiProblemException 404 when the tenant row is gone
     */
    @PreAuthorize("hasAuthority('PERM_ORDERING_PAUSE')")
    @Transactional
    public OrderingStateView resume() {
        TenantId tenant = TenantContext.requireTenantId();
        Restaurant restaurant = restaurants.findWithWriteLockById(tenant.value()).orElseThrow(this::tenantMissing);
        Instant pausedAt = restaurant.getOrderingPausedAt();
        restaurant.resumeOrdering();
        OrderingState state = restaurants.saveAndFlush(restaurant).orderingState();
        audit.record(AuditEvent.ORDERING_RESUMED, tenant.value(), restaurant.getName(), AuditDetails.NONE);
        LOG.info("Ordering resumed pausedForSeconds={}",
                pausedAt == null ? 0 : Duration.between(pausedAt, clock.instant()).toSeconds());
        return OrderingStateView.of(state);
    }

    /**
     * Refuses a change of payment model while a table is mid-dinner. Switching under an open tab would strand a
     * bill no screen can settle, so the refusal names the tables that are still open: it is a five-minute wait,
     * once. A null requested mode is "leave it unchanged" and therefore never reaches the tab query at all.
     */
    private void requireModeChangeAllowed(TenantId tenant, OrderingMode stored, OrderingMode requested) {
        if (requested == null || requested == stored) {
            return;
        }
        List<String> openTabs = tabs.liveTabTableLabels(tenant, OPEN_TAB_NAMES);
        if (openTabs.isEmpty()) {
            return;
        }
        LOG.info("Ordering mode change refused: tabs are still open openTabs={}", openTabs.size());
        throw TabRules.modeChangeBlocked(String.join(", ", openTabs));
    }

    /**
     * The permit fields and the series fields each get a row of their own beside {@code TAX_IDENTITY_UPDATED},
     * because an auditor reading the trail asks about the permit and about the numbering as separate things. Field
     * names only: a permit number is the restaurant's registration data, and the trail records who changed what.
     */
    private void recordPermitAndSeriesChanges(TenantId tenant, String name, TaxSettings previous,
            TaxSettings next) {
        List<String> permitFields = TaxSettings.changedPermitFields(previous, next);
        if (!permitFields.isEmpty()) {
            audit.record(AuditEvent.BIR_PERMIT_UPDATED, tenant.value(), name,
                    AuditDetails.of(AuditEvent.BIR_PERMIT_UPDATED)
                            .names("changedFields", permitFields)
                            .build());
        }
        List<String> seriesFields = TaxSettings.changedSeriesFields(previous, next);
        if (!seriesFields.isEmpty()) {
            audit.record(AuditEvent.RECEIPT_SERIES_CHANGED, tenant.value(), name,
                    AuditDetails.of(AuditEvent.RECEIPT_SERIES_CHANGED)
                            .names("changedFields", seriesFields)
                            .build());
        }
    }

    /**
     * The series start and end are immutable once the restaurant has issued its first receipt. Moving the start
     * afterwards would mint a number that is already printed, which the receipt number's unique key would refuse
     * inside a paid sale's first receipt read — days later, to a cashier who changed nothing. The prefix stays
     * editable, because it is frozen per receipt and so never restates an issued document.
     */
    private void requireSeriesRangeMovable(TenantId tenant, TaxSettings previous, TaxSettings next) {
        if (!TaxSettings.seriesRangeMoved(previous, next)) {
            return;
        }
        if (receiptNumbers.lastSequenceNumber(tenant).isEmpty()) {
            return;
        }
        LOG.info("Settings save refused: the invoice series range cannot move after the first receipt");
        throw new ApiProblemException(HttpStatus.BAD_REQUEST,
                "This restaurant has already issued receipts, so the invoice series start and end can no longer "
                        + "change. The prefix can.", INVOICE_SERIES_LOCKED);
    }

    private SettingsView view(Restaurant restaurant, List<OpeningHours.Window> windows) {
        List<String> supported = supportedMethods(restaurant.tenantId());
        List<String> selected = restaurant.selectedPaymentMethods().orElse(null);
        return new SettingsView(restaurant.getName(), restaurant.getSlug(), restaurant.getOrderingMode(),
                restaurant.getLogoImageId(),
                windows.stream().map(RestaurantSettingsService::hourView).toList(),
                OpeningHours.TIME_ZONE, OpeningHours.openAt(clock.instant(), windows),
                new PaymentMethodsView(supported, selected, PaymentMethod.effective(supported, selected)),
                OrderingStateView.of(restaurant.orderingState()), restaurant.getServiceChargeRateBp(),
                TaxSettingsView.of(restaurant.taxSettings(), restaurant.getName(),
                        receiptNumbers.lastSequenceNumber(restaurant.tenantId()).orElse(null)),
                privacyView(restaurant),
                restaurant.getUpdatedAt());
    }

    /**
     * The privacy card. The two counters are the point of it: the pre-program history has a size, and so does what
     * the retention policy has already destroyed, which is how a restaurant can see that the program is running
     * rather than take the screen's word for it.
     */
    private PrivacySettingsView privacyView(Restaurant restaurant) {
        PrivacyProgram program = restaurant.privacyProgram();
        TenantId tenant = restaurant.tenantId();
        return new PrivacySettingsView(program.claimEvidenceRetentionDays(), program.staffChangeRetentionDays(),
                program.dsrRecordRetentionDays(),
                program.dpoContactPresent()
                        ? new PrivacyDpoView(program.dpoName(), program.dpoEmail(), program.dpoPhone()) : null,
                program.npcRegistrationNumber(), program.consentRequiredFrom(),
                restaurant.getPrivacyNoticeVersion(), restaurant.getPrivacyNoticePublishedAt(),
                claimEvidence.claimsWithoutConsentCount(tenant),
                claimEvidence.claimsWithPurgedEvidenceCount(tenant),
                AUDIT_TRAIL_RETENTION);
    }

    /**
     * Normalizes the tax block before anything is written. The value that failed is never echoed back: the message
     * names the field and the rule only.
     */
    private static TaxSettings taxSettings(TaxSettingsRequest request) {
        try {
            return TaxSettings.of(request.vatRegistration(), request.registeredName(), request.tin(),
                    request.businessAddress(), request.branchCode(), request.birPermit(),
                    request.invoiceSeries(), request.birPermitNumber(), request.birPermitIssuedOn(),
                    request.birPermitValidUntil(), request.birMin(), request.birSerialNumber(),
                    request.birAccreditationNumber(), request.invoiceSeriesPrefix(),
                    request.invoiceSeriesStart(), request.invoiceSeriesEnd());
        } catch (IllegalArgumentException e) {
            LOG.debug("Tax settings refused: the document failed its own format rules");
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, e.getMessage(), TAX_SETTINGS_INVALID);
        }
    }

    private static OpeningHourView hourView(OpeningHours.Window window) {
        return new OpeningHourView(window.dayOfWeek(), OpeningHours.format(window.opensMinute()),
                OpeningHours.format(window.closesMinute()));
    }

    private List<OpeningHours.Window> windowsOf(TenantId tenant) {
        return openingHours.findByRestaurantIdOrderByDayOfWeekAscOpensMinuteAsc(tenant.value()).stream()
                .map(OpeningHour::window)
                .toList();
    }

    /** Parses and checks the requested windows before anything is written. */
    private static List<OpeningHours.Window> windowsOf(List<OpeningHourRequest> requested) {
        try {
            List<OpeningHours.Window> windows = requested.stream()
                    .map(hour -> new OpeningHours.Window(hour.dayOfWeek(),
                            OpeningHours.parseOpeningMinute(hour.opensAt()),
                            OpeningHours.parseClosingMinute(hour.closesAt())))
                    .toList();
            return OpeningHours.requireValid(windows);
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
    }

    /**
     * An unknown image and another restaurant's image get the same message, so a foreign id discloses nothing.
     */
    private UUID requireOwnedLogo(TenantId tenant, UUID logoImageId) {
        if (logoImageId == null) {
            return null;
        }
        if (!images.isOwnedBy(tenant, logoImageId)) {
            throw invalid(LOGO_DETAIL);
        }
        return logoImageId;
    }

    /** The restaurant may only pick from what its stored PayMongo credentials enable. */
    private List<String> requireSupportedMethods(TenantId tenant, List<String> requested) {
        if (requested == null) {
            return null;
        }
        List<String> canonical;
        try {
            canonical = PaymentMethod.canonicalize(requested);
        } catch (IllegalArgumentException e) {
            throw invalid("Choose payment methods among card, gcash, paymaya and qrph.");
        }
        List<String> supported = supportedMethods(tenant);
        if (supported.isEmpty()) {
            LOG.warn("Payment-method selection refused: no credentials are stored for the active environment");
            throw invalid(METHODS_NOT_READY_DETAIL);
        }
        if (!supported.containsAll(canonical)) {
            LOG.info("Payment-method selection refused: not covered by the stored credentials");
            throw invalid(METHODS_UNSUPPORTED_DETAIL);
        }
        return canonical;
    }

    /**
     * What the active PayMongo environment supports. An unset or unreadable {@code quickdish.payment.environment}
     * reads as "no setup yet" rather than failing the screen; the server cannot take payments in that state either.
     */
    private List<String> supportedMethods(TenantId tenant) {
        try {
            return credentials.supportedMethods(tenant.value(),
                    PaymentEnvironment.parse(configuredPaymentEnvironment));
        } catch (IllegalArgumentException e) {
            return List.of();
        }
    }

    /** Trims the note, treats blank as none, and refuses control characters. */
    private static String normalizedNote(String note) {
        if (note == null) {
            return null;
        }
        String trimmed = note.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > Restaurant.PAUSE_NOTE_MAX) {
            throw invalid("Keep the note to 140 characters.");
        }
        if (trimmed.chars().anyMatch(Character::isISOControl)) {
            throw invalid("The note must not contain control characters.");
        }
        return trimmed;
    }

    private static ApiProblemException invalid(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, message);
    }

    private ApiProblemException tenantMissing() {
        LOG.warn("Settings requested for a restaurant that no longer exists");
        return new ApiProblemException(HttpStatus.NOT_FOUND, NOT_FOUND_DETAIL);
    }
}
