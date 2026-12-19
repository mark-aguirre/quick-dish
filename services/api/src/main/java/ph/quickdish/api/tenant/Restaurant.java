package ph.quickdish.api.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.ServiceCharge;

/** A restaurant: the tenant. Its id is the tenant key of every tenant-owned row. */
@Entity
@Table(name = "restaurants")
public class Restaurant {

    static final int PAUSE_NOTE_MAX = 140;

    private static final Pattern SLUG = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");
    private static final int SLUG_MIN = 3;
    private static final int SLUG_MAX = 63;
    private static final int NAME_MAX = 120;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, updatable = false, length = SLUG_MAX)
    private String slug;

    @Column(nullable = false, length = NAME_MAX)
    private String name;

    @Column(nullable = false)
    private boolean active = true;

    /** The restaurant's own pause switch. The ordering path reads it under the lock it already takes on this row. */
    @Column(name = "accepting_orders", nullable = false)
    private boolean acceptingOrders = true;

    @Column(name = "ordering_paused_at")
    private Instant orderingPausedAt;

    @Column(name = "ordering_pause_note", length = PAUSE_NOTE_MAX)
    private String orderingPauseNote;

    @Column(name = "logo_image_id")
    private UUID logoImageId;

    /** The methods this restaurant offers at checkout, or null to follow whatever its PayMongo setup enables. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "enabled_payment_methods", columnDefinition = "text[]")
    private String[] enabledPaymentMethods;

    /**
     * Whether this restaurant's prices carry VAT. It is read on the ordering path from the row that path already
     * locks, so the registration a new order is priced under costs no extra query.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "vat_registration", nullable = false)
    private VatRegistration vatRegistration = VatRegistration.VAT_REGISTERED;

    /**
     * The dine-in service charge this restaurant adds, in basis points: zero is off, which is where every
     * restaurant starts and what every restaurant that existed before this column read. It is read on the ordering
     * path from the row that path already share-locks, so snapshotting it onto a new order costs no extra query.
     */
    @Column(name = "service_charge_rate_bp", nullable = false)
    private int serviceChargeRateBp;

    /**
     * Which payment model this restaurant runs. It is read on the order path from the row checkout already
     * share-locks, so the mode costs no extra query and a change made mid-checkout serialises against the order it
     * would affect, exactly as the pause switch and the service-charge rate already do.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "ordering_mode", nullable = false, length = 16)
    private OrderingMode orderingMode = OrderingMode.PAY_PER_ORDER;

    @Column(name = "tax_registered_name", length = 200)
    private String taxRegisteredName;

    /** Digits only, nine or twelve. Business-registry data: it is never logged and never in {@code toString}. */
    @Column(name = "tin", length = 12)
    private String tin;

    @Column(name = "business_address", length = 300)
    private String businessAddress;

    @Column(name = "branch_code", length = 5)
    private String branchCode;

    @Column(name = "bir_permit", length = 300)
    private String birPermit;

    @Column(name = "invoice_series", length = 300)
    private String invoiceSeries;

    /**
     * The structured permit fields, beside the free text above rather than instead of it: a restaurant may already
     * have typed text that issued receipts froze, and parsing it into tax fields is a guess. Each is printed
     * verbatim and frozen onto every receipt as it is issued.
     */
    @Column(name = "bir_permit_number", length = 60)
    private String birPermitNumber;

    @Column(name = "bir_permit_issued_on")
    private LocalDate birPermitIssuedOn;

    @Column(name = "bir_permit_valid_until")
    private LocalDate birPermitValidUntil;

    @Column(name = "bir_min", length = 40)
    private String birMin;

    @Column(name = "bir_serial_number", length = 40)
    private String birSerialNumber;

    @Column(name = "bir_accreditation_number", length = 60)
    private String birAccreditationNumber;

    /**
     * The invoice series: a printed prefix and a one-time start offset over the gap-free receipt counter, which is
     * itself untouched. A start of 1 prints exactly what every existing receipt printed.
     */
    @Column(name = "invoice_series_prefix", length = 8)
    private String invoiceSeriesPrefix;

    @Column(name = "invoice_series_start", nullable = false)
    private long invoiceSeriesStart = TaxSettings.SERIES_MIN;

    @Column(name = "invoice_series_end")
    private Long invoiceSeriesEnd;

    /**
     * When the open-shift requirement started applying to this restaurant, which is when {@code V36} ran. Cash
     * settled before it legitimately carries no shift; cash settled after it and carrying none is a bug, and that
     * is the line the unattributed-cash figures of a register read draw.
     */
    @Column(name = "cash_shift_enforced_from", nullable = false, updatable = false,
            insertable = false)
    private Instant cashShiftEnforcedFrom;

    /**
     * Which version of the shipped privacy notice this restaurant publishes, and who said so when. The text is
     * versioned in code (one document a lawyer can review), so what a restaurant stores is the decision to publish
     * it rather than the words.
     */
    @Column(name = "privacy_notice_version", length = 40)
    private String privacyNoticeVersion;

    @Column(name = "privacy_notice_published_at")
    private Instant privacyNoticePublishedAt;

    @Column(name = "privacy_notice_published_by")
    private UUID privacyNoticePublishedBy;

    @Column(name = "dpo_name", length = 120)
    private String dpoName;

    @Column(name = "dpo_email", length = 254)
    private String dpoEmail;

    @Column(name = "dpo_phone", length = 32)
    private String dpoPhone;

    @Column(name = "npc_registration_number", length = 60)
    private String npcRegistrationNumber;

    /**
     * The three retention periods, each defaulted and bounded by {@code V37} as well as by the settings service,
     * because a statutory minimum should not be enforceable and editable by the same person. They are
     * {@code insertable = false} for the same reason {@code cashShiftEnforcedFrom} is: the catalogue default is the
     * value a new restaurant starts with, and an entity that inserted a zero would be refused by the bounds check.
     */
    @Column(name = "claim_evidence_retention_days", nullable = false, insertable = false)
    private int claimEvidenceRetentionDays = PrivacyProgram.CLAIM_EVIDENCE_DEFAULT_DAYS;

    @Column(name = "staff_change_retention_days", nullable = false, insertable = false)
    private int staffChangeRetentionDays = PrivacyProgram.STAFF_CHANGE_DEFAULT_DAYS;

    @Column(name = "dsr_record_retention_days", nullable = false, insertable = false)
    private int dsrRecordRetentionDays = PrivacyProgram.DSR_RECORD_DEFAULT_DAYS;

    /**
     * From when a statutory claim must carry a privacy-notice acknowledgement. {@code V37} sets it seven days
     * ahead, which is the grace the deploy needs: the claim request bodies refuse unknown fields, so neither
     * deploy order avoids a broken window, and a 400 in the middle of a senior citizen's checkout is the one
     * failure this program must not cause.
     */
    @Column(name = "consent_required_from", nullable = false, insertable = false)
    private Instant consentRequiredFrom;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Restaurant() {
    }

    private Restaurant(String slug, String name) {
        this.slug = slug;
        this.name = name;
    }

    /**
     * Creates a restaurant with a normalized slug.
     *
     * @throws IllegalArgumentException when the slug or name is invalid
     */
    public static Restaurant create(String slug, String name) {
        String normalizedSlug = normalizeSlug(slug);
        // Reject non-ASCII before it can be folded: e.g. the Kelvin sign U+212A lowercases to 'k'.
        if (!slug.strip().chars().allMatch(c -> c < 0x80)
                || normalizedSlug.length() < SLUG_MIN || normalizedSlug.length() > SLUG_MAX
                || !SLUG.matcher(normalizedSlug).matches()) {
            throw new IllegalArgumentException(
                    "Slug must be 3-63 characters of lowercase letters, digits and single hyphens");
        }
        return new Restaurant(normalizedSlug, requireValidName(name));
    }

    /**
     * The one display-name rule, shared by provisioning and the restaurant's own settings so the two cannot drift.
     *
     * @return the trimmed name
     * @throws IllegalArgumentException when the name is blank, too long or contains control characters
     */
    public static String requireValidName(String name) {
        String trimmedName = Objects.requireNonNull(name, "name").strip();
        if (trimmedName.isEmpty() || trimmedName.length() > NAME_MAX
                || trimmedName.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Name must be 1-120 characters without control characters");
        }
        return trimmedName;
    }

    /** Renames the restaurant. The slug never changes: printed QR codes resolve through it. */
    void rename(String name) {
        this.name = requireValidName(name);
    }

    /** Points the logo at one of this restaurant's own images, or clears it with null. */
    void setLogoImageId(UUID imageId) {
        this.logoImageId = imageId;
    }

    /**
     * Narrows the payment methods offered at checkout to the given canonical subset, or follows the PayMongo setup
     * again when given null.
     */
    void selectPaymentMethods(List<String> methods) {
        this.enabledPaymentMethods = methods == null ? null : methods.toArray(String[]::new);
    }

    /**
     * Replaces the whole tax identity, which is how the settings document replaces every other block: a field the
     * administrator cleared is cleared here, so {@code tin}, {@code birPermit} and {@code invoiceSeries} are
     * clearable at all.
     */
    void replaceTaxSettings(TaxSettings tax) {
        Objects.requireNonNull(tax, "tax");
        this.vatRegistration = tax.vatRegistration();
        this.taxRegisteredName = tax.registeredName();
        this.tin = tax.tin();
        this.businessAddress = tax.businessAddress();
        this.branchCode = tax.branchCode();
        this.birPermit = tax.birPermit();
        this.invoiceSeries = tax.invoiceSeries();
        this.birPermitNumber = tax.birPermitNumber();
        this.birPermitIssuedOn = tax.birPermitIssuedOn();
        this.birPermitValidUntil = tax.birPermitValidUntil();
        this.birMin = tax.birMin();
        this.birSerialNumber = tax.birSerialNumber();
        this.birAccreditationNumber = tax.birAccreditationNumber();
        this.invoiceSeriesPrefix = tax.invoiceSeriesPrefix();
        this.invoiceSeriesStart = tax.invoiceSeriesStart();
        this.invoiceSeriesEnd = tax.invoiceSeriesEnd();
    }

    /**
     * Sets the dine-in service charge rate, in basis points. Zero switches it off, which is what an administrator
     * clearing the field means and what the whole-document replace does when the field is absent. Orders already
     * created keep the rate they snapshotted, so this only changes what the next order is charged.
     */
    void setServiceChargeRateBp(int rateBasisPoints) {
        this.serviceChargeRateBp = ServiceCharge.requireRate(rateBasisPoints);
    }

    /**
     * Switches the payment model. A null is "leave it unchanged" and never "switch tabs off": the settings save is
     * a whole-document replace, so an older client, or a partial form, would otherwise return a restaurant to
     * pay-per-order and strand every open tab by omitting a field it has never heard of.
     */
    void setOrderingMode(OrderingMode mode) {
        if (mode != null) {
            this.orderingMode = mode;
        }
    }

    /**
     * Stops new orders. Repeating a pause keeps the original {@code pausedAt} (the switch is idempotent) but takes
     * the latest note, so staff can reword the message diners see without reopening.
     */
    void pauseOrdering(String note, Instant at) {
        Objects.requireNonNull(at, "at");
        if (acceptingOrders) {
            // Truncated to what timestamptz keeps, so the time this pause answers is the time every later read
            // of the same pause answers; otherwise a repeated pause would report two different instants.
            this.orderingPausedAt = at.truncatedTo(ChronoUnit.MICROS);
        }
        this.acceptingOrders = false;
        this.orderingPauseNote = note == null || note.isBlank() ? null : note;
    }

    /** Takes new orders again and clears the pause note. */
    void resumeOrdering() {
        this.acceptingOrders = true;
        this.orderingPausedAt = null;
        this.orderingPauseNote = null;
    }

    /** The one normalization used for every slug write and lookup: trim and lowercase. */
    public static String normalizeSlug(String slug) {
        return Objects.requireNonNull(slug, "slug").strip().toLowerCase(Locale.ROOT);
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public TenantId tenantId() {
        return new TenantId(id);
    }

    public String getSlug() {
        return slug;
    }

    public String getName() {
        return name;
    }

    public boolean isActive() {
        return active;
    }

    boolean isAcceptingOrders() {
        return acceptingOrders;
    }

    Instant getOrderingPausedAt() {
        return orderingPausedAt;
    }

    String getOrderingPauseNote() {
        return orderingPauseNote;
    }

    UUID getLogoImageId() {
        return logoImageId;
    }

    /** The registration every new order of this restaurant is priced under. */
    public VatRegistration getVatRegistration() {
        return vatRegistration;
    }

    public int getServiceChargeRateBp() {
        return serviceChargeRateBp;
    }

    /** The payment model this restaurant runs; a row written before the column existed reads pay-per-order. */
    public OrderingMode getOrderingMode() {
        return orderingMode == null ? OrderingMode.PAY_PER_ORDER : orderingMode;
    }

    /** The tax identity as it now stands; the registered name is null until an administrator entered one. */
    TaxSettings taxSettings() {
        return new TaxSettings(vatRegistration, taxRegisteredName, tin, businessAddress, branchCode, birPermit,
                invoiceSeries, birPermitNumber, birPermitIssuedOn, birPermitValidUntil, birMin, birSerialNumber,
                birAccreditationNumber, invoiceSeriesPrefix,
                invoiceSeriesStart == 0 ? TaxSettings.SERIES_MIN : invoiceSeriesStart, invoiceSeriesEnd);
    }

    /** When this restaurant's cash had to start naming a shift, which is when the shift migration ran. */
    Instant getCashShiftEnforcedFrom() {
        return cashShiftEnforcedFrom;
    }

    /** The privacy program as it now stands: the three periods, the controller contact and the consent cutoff. */
    PrivacyProgram privacyProgram() {
        return new PrivacyProgram(claimEvidenceRetentionDays, staffChangeRetentionDays, dsrRecordRetentionDays,
                dpoName, dpoEmail, dpoPhone, npcRegistrationNumber, consentRequiredFrom);
    }

    /**
     * Replaces the whole privacy block, exactly as the tax block replaces: a field the administrator cleared is
     * cleared here. The periods arrive already bounded by {@link PrivacyProgram}, and the database bounds them
     * again, so neither this entity nor a direct update can go below a statutory floor.
     */
    void replacePrivacyProgram(PrivacyProgram program) {
        Objects.requireNonNull(program, "program");
        this.claimEvidenceRetentionDays = program.claimEvidenceRetentionDays();
        this.staffChangeRetentionDays = program.staffChangeRetentionDays();
        this.dsrRecordRetentionDays = program.dsrRecordRetentionDays();
        this.dpoName = program.dpoName();
        this.dpoEmail = program.dpoEmail();
        this.dpoPhone = program.dpoPhone();
        this.npcRegistrationNumber = program.npcRegistrationNumber();
        this.consentRequiredFrom = program.consentRequiredFrom();
    }

    /** Which version of the shipped notice this restaurant publishes, or null when it has published none. */
    String getPrivacyNoticeVersion() {
        return privacyNoticeVersion;
    }

    Instant getPrivacyNoticePublishedAt() {
        return privacyNoticePublishedAt;
    }

    UUID getPrivacyNoticePublishedBy() {
        return privacyNoticePublishedBy;
    }

    /**
     * Records that this restaurant publishes the version this build ships. The three columns move together,
     * because "published" is one fact: a version with no instant would leave the console unable to say who
     * published what.
     */
    void publishPrivacyNotice(String version, UUID publishedBy, Instant at) {
        this.privacyNoticeVersion = Objects.requireNonNull(version, "version");
        this.privacyNoticePublishedBy = Objects.requireNonNull(publishedBy, "publishedBy");
        this.privacyNoticePublishedAt = Objects.requireNonNull(at, "at").truncatedTo(ChronoUnit.MICROS);
    }

    int getClaimEvidenceRetentionDays() {
        return claimEvidenceRetentionDays;
    }

    int getStaffChangeRetentionDays() {
        return staffChangeRetentionDays;
    }

    int getDsrRecordRetentionDays() {
        return dsrRecordRetentionDays;
    }

    /** From when a statutory claim of this restaurant must carry a privacy-notice acknowledgement. */
    Instant getConsentRequiredFrom() {
        return consentRequiredFrom;
    }

    /** The restaurant's own choice of payment methods, or empty when it follows its PayMongo setup. */
    Optional<List<String>> selectedPaymentMethods() {
        return enabledPaymentMethods == null ? Optional.empty() : Optional.of(List.of(enabledPaymentMethods));
    }

    /** The accepting-orders switch as a value other features can read. */
    OrderingState orderingState() {
        return new OrderingState(acceptingOrders, orderingPausedAt, orderingPauseNote, updatedAt);
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
