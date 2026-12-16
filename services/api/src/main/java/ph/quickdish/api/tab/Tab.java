package ph.quickdish.api.tab;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One table's running bill. It is opened by the first round placed at that table and closes when the paid shares
 * sum to the amount due, or when a member of staff closes it. The access token is held as its SHA-256, for lookup,
 * and as an AES-GCM sealed copy bound to this restaurant and tab, opened only when the same table opens or joins
 * its tab again.
 *
 * <p>Money is whole centavos. {@code amountDueCentavos} is a running total while the tab is {@code OPEN} and frozen
 * while it is {@code SETTLING}; {@code paidCentavos} is recomputed from the paid shares under this row's lock at
 * every settlement, never incremented from a value a caller read earlier, and the database refuses a paid total
 * above the amount due.
 */
@Entity
@Table(name = "tabs")
class Tab implements TenantScoped {

    /** Assigned before the insert: the sealed access token is bound to it. */
    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "public_id", nullable = false, updatable = false)
    private UUID publicId;

    /** The table the bill belongs to. A move rewrites it, and the live rounds' labels with it. */
    @Column(name = "table_id", nullable = false)
    private UUID tableId;

    @Column(name = "table_label", nullable = false)
    private String tableLabel;

    @Column(name = "restaurant_name", nullable = false, updatable = false)
    private String restaurantName;

    @Column(name = "business_date", nullable = false, updatable = false)
    private LocalDate businessDate;

    @Column(name = "tab_number", nullable = false, updatable = false)
    private int tabNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private TabStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "closed_reason", length = 20)
    private TabCloseReason closedReason;

    @Column(name = "closed_by_staff_id")
    private UUID closedByStaffId;

    @Column(name = "closed_at")
    private Instant closedAt;

    /** When the sweep found this tab inactive for longer than the configured window. A flag, never a void. */
    @Column(name = "flagged_at")
    private Instant flaggedAt;

    /** Snapshotted when the tab opens, so one bill never carries two rates. */
    @Column(name = "service_charge_rate_bp", nullable = false, updatable = false)
    private int serviceChargeRateBp;

    @Column(name = "amount_due_centavos", nullable = false)
    private long amountDueCentavos;

    @Column(name = "paid_centavos", nullable = false)
    private long paidCentavos;

    @Column(name = "unpaid_centavos", nullable = false)
    private long unpaidCentavos;

    @Column(name = "access_token_hash", nullable = false, updatable = false)
    private byte[] accessTokenHash;

    @Column(name = "access_token_key_version", nullable = false, updatable = false)
    private int accessTokenKeyVersion;

    @Column(name = "access_token_nonce", nullable = false, updatable = false)
    private byte[] accessTokenNonce;

    @Column(name = "access_token_ciphertext", nullable = false, updatable = false)
    private byte[] accessTokenCiphertext;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Tab() {
    }

    /** A new, open tab. Its amount due is zero until its first round is priced into it. */
    static Tab open(TenantId tenant, UUID id, UUID tableId, String tableLabel, String restaurantName,
            LocalDate businessDate, int tabNumber, int serviceChargeRateBp, byte[] accessTokenHash,
            EncryptedValue sealedAccessToken, Instant now) {
        Tab tab = new Tab();
        tab.id = Objects.requireNonNull(id, "id");
        tab.restaurantId = tenant.value();
        tab.publicId = UUID.randomUUID();
        tab.tableId = Objects.requireNonNull(tableId, "tableId");
        tab.tableLabel = Objects.requireNonNull(tableLabel, "tableLabel");
        tab.restaurantName = Objects.requireNonNull(restaurantName, "restaurantName");
        tab.businessDate = Objects.requireNonNull(businessDate, "businessDate");
        tab.tabNumber = tabNumber;
        tab.status = TabStatus.OPEN;
        tab.serviceChargeRateBp = serviceChargeRateBp;
        tab.amountDueCentavos = 0;
        tab.paidCentavos = 0;
        tab.unpaidCentavos = 0;
        tab.accessTokenHash = accessTokenHash;
        tab.accessTokenKeyVersion = sealedAccessToken.keyVersion();
        tab.accessTokenNonce = sealedAccessToken.nonce();
        tab.accessTokenCiphertext = sealedAccessToken.ciphertext();
        tab.createdAt = now;
        tab.updatedAt = now;
        return tab;
    }

    /**
     * The running total of an open tab, recomputed from its live rounds. A settling tab's total is frozen by its
     * plan, so this refuses to move it: the amount a diner is looking at on the hosted checkout page must stay the
     * amount they owe.
     */
    void recordRunningTotal(long amountDueCentavos, Instant now) {
        if (status != TabStatus.OPEN) {
            throw new IllegalStateException("Tab is %s, so its amount due is frozen".formatted(status));
        }
        this.amountDueCentavos = amountDueCentavos;
        this.flaggedAt = null;
        this.updatedAt = now;
    }

    /** A plan was created: the tab settles and its amount due is the plan's. */
    void startSettling(long amountDueCentavos, Instant now) {
        if (status != TabStatus.OPEN) {
            throw new IllegalStateException("Tab is %s, expected OPEN".formatted(status));
        }
        this.status = TabStatus.SETTLING;
        this.amountDueCentavos = amountDueCentavos;
        this.flaggedAt = null;
        this.updatedAt = now;
    }

    /** The plan was cancelled with nothing paid: the tab takes rounds again. */
    void reopen(long amountDueCentavos, Instant now) {
        if (status != TabStatus.SETTLING) {
            throw new IllegalStateException("Tab is %s, expected SETTLING".formatted(status));
        }
        this.status = TabStatus.OPEN;
        this.amountDueCentavos = amountDueCentavos;
        this.updatedAt = now;
    }

    /**
     * The paid total as recomputed from this tab's paid shares, never incremented from a value read earlier. The
     * database refuses a total above the amount due, which is what makes "no overpayment" a fact rather than a
     * check that is correct until the next code path.
     */
    void recordPaid(long paidCentavos, Instant now) {
        this.paidCentavos = paidCentavos;
        this.flaggedAt = null;
        this.updatedAt = now;
    }

    /**
     * The bill is finished. A close always says why and what it left unpaid, so a walkout is a number in the
     * report rather than a missing row.
     *
     * @param closedByStaffId the member of staff who closed it, or null when the shares closed it themselves
     */
    void close(TabCloseReason reason, UUID closedByStaffId, long unpaidCentavos, Instant now) {
        if (status == TabStatus.CLOSED) {
            throw new IllegalStateException("Tab is already closed");
        }
        this.status = TabStatus.CLOSED;
        this.closedReason = Objects.requireNonNull(reason, "reason");
        this.closedByStaffId = closedByStaffId;
        this.closedAt = now;
        this.unpaidCentavos = unpaidCentavos;
        this.updatedAt = now;
    }

    /** The party changed tables, so the bill goes with them. */
    void moveTo(UUID tableId, String tableLabel, Instant now) {
        if (status == TabStatus.CLOSED) {
            throw new IllegalStateException("A closed tab cannot be moved");
        }
        this.tableId = Objects.requireNonNull(tableId, "tableId");
        this.tableLabel = Objects.requireNonNull(tableLabel, "tableLabel");
        this.updatedAt = now;
    }

    /** The sweep found the tab inactive. A flag is a prompt for a person and releases nothing. */
    void flag(Instant at) {
        this.flaggedAt = at;
        this.updatedAt = at;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getPublicId() {
        return publicId;
    }

    UUID getTableId() {
        return tableId;
    }

    String getTableLabel() {
        return tableLabel;
    }

    String getRestaurantName() {
        return restaurantName;
    }

    LocalDate getBusinessDate() {
        return businessDate;
    }

    int getTabNumber() {
        return tabNumber;
    }

    TabStatus getStatus() {
        return status;
    }

    TabCloseReason getClosedReason() {
        return closedReason;
    }

    Instant getClosedAt() {
        return closedAt;
    }

    Instant getFlaggedAt() {
        return flaggedAt;
    }

    int getServiceChargeRateBp() {
        return serviceChargeRateBp;
    }

    long getAmountDueCentavos() {
        return amountDueCentavos;
    }

    long getPaidCentavos() {
        return paidCentavos;
    }

    long getUnpaidCentavos() {
        return unpaidCentavos;
    }

    byte[] getAccessTokenHash() {
        return accessTokenHash;
    }

    /** The sealed access token as stored; only {@link TabTokenSealer} opens it. */
    EncryptedValue sealedAccessToken() {
        return new EncryptedValue(accessTokenKeyVersion, accessTokenNonce, accessTokenCiphertext);
    }

    long getVersion() {
        return version;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
