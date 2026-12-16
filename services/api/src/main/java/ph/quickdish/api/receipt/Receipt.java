package ph.quickdish.api.receipt;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;
import ph.quickdish.api.tenant.VatRegistration;

/**
 * One issued receipt: the immutable number, the legal identity the restaurant had when it was issued and the
 * amounts the order was charged. Every column is {@code updatable = false} and the table has no {@code updated_at},
 * because a receipt handed to a diner is never rewritten: a reversal is a credit note, not an edit.
 *
 * <p>What is frozen here is only what could otherwise move: an administrator fixing the business address tomorrow
 * must not change a document already handed over. The lines, the promotions, the claim status and the credit notes
 * are rendered at read time from rows that are themselves append-only.
 */
@Entity
@Table(name = "receipts")
class Receipt implements TenantScoped {

    /** The sequence is printed zero-padded to ten digits, with no invented series prefix. */
    static final String NUMBER_FORMAT = "%010d";

    @Id
    @Column(updatable = false)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    /** The order this receipt was issued for, or null when the purchaser bought one share of a tab. */
    @Column(name = "order_id", updatable = false)
    private UUID orderId;

    /**
     * The share this receipt was issued for, or null when its subject is an order. Exactly one is always set.
     * There is one receipt per paid share and none for the tab, because each payer is a purchaser entitled to an
     * invoice for what they paid, and a Senior or PWD claimant in particular must hold one that names them; a
     * single tab receipt could do neither, and issuing both would double-report the restaurant's gross receipts.
     */
    @Column(name = "tab_share_id", updatable = false)
    private UUID tabShareId;

    @Column(name = "calculation_snapshot_id", nullable = false, updatable = false)
    private UUID calculationSnapshotId;

    @Column(name = "sequence_number", nullable = false, updatable = false)
    private long sequenceNumber;

    @Column(name = "receipt_number", nullable = false, updatable = false, length = 20)
    private String receiptNumber;

    @Column(name = "issued_at", nullable = false, updatable = false)
    private Instant issuedAt;

    @Column(name = "official", nullable = false, updatable = false)
    private boolean official;

    @Enumerated(EnumType.STRING)
    @Column(name = "vat_registration", nullable = false, updatable = false)
    private VatRegistration vatRegistration;

    @Column(name = "registered_name", nullable = false, updatable = false, length = 200)
    private String registeredName;

    @Column(name = "trade_name", nullable = false, updatable = false, length = 120)
    private String tradeName;

    @Column(name = "tin", updatable = false, length = 12)
    private String tin;

    @Column(name = "business_address", updatable = false, length = 300)
    private String businessAddress;

    @Column(name = "branch_code", updatable = false, length = 5)
    private String branchCode;

    @Column(name = "bir_permit", updatable = false, length = 300)
    private String birPermit;

    @Column(name = "invoice_series", updatable = false, length = 300)
    private String invoiceSeries;

    @Column(name = "payment_method", updatable = false, length = 20)
    private String paymentMethod;

    @Column(name = "gross_centavos", nullable = false, updatable = false)
    private long grossCentavos;

    @Column(name = "merchant_discount_centavos", nullable = false, updatable = false)
    private long merchantDiscountCentavos;

    /**
     * The service charge this sale carried. It is stated for the document's own line and is already inside the
     * sale classes below, so the reconcile constraint on this table needs no term for it.
     */
    @Column(name = "service_charge_centavos", nullable = false, updatable = false)
    private long serviceChargeCentavos;

    @Column(name = "vatable_sales_centavos", nullable = false, updatable = false)
    private long vatableSalesCentavos;

    @Column(name = "vat_amount_centavos", nullable = false, updatable = false)
    private long vatAmountCentavos;

    @Column(name = "vat_exempt_sales_centavos", nullable = false, updatable = false)
    private long vatExemptSalesCentavos;

    @Column(name = "zero_rated_sales_centavos", nullable = false, updatable = false)
    private long zeroRatedSalesCentavos;

    @Column(name = "non_vat_sales_centavos", nullable = false, updatable = false)
    private long nonVatSalesCentavos;

    @Column(name = "statutory_discount_centavos", nullable = false, updatable = false)
    private long statutoryDiscountCentavos;

    @Column(name = "total_due_centavos", nullable = false, updatable = false)
    private long totalDueCentavos;

    protected Receipt() {
    }

    /**
     * The row one issue writes.
     *
     * @param sequenceNumber the restaurant's own next number, taken from its counter inside this transaction
     * @param registeredName the registered business name, or the trade name when there is none
     */
    static Receipt issue(TenantId tenant, UUID orderId, UUID calculationSnapshotId, long sequenceNumber,
            boolean official, VatRegistration vatRegistration, String registeredName, String tradeName,
            String tin, String businessAddress, String branchCode, String birPermit, String invoiceSeries,
            String paymentMethod, ReceiptAmounts amounts, Instant issuedAt) {
        return row(tenant, orderId, null, calculationSnapshotId, sequenceNumber, official, vatRegistration,
                registeredName, tradeName, tin, businessAddress, branchCode, birPermit, invoiceSeries,
                paymentMethod, amounts, issuedAt);
    }

    /** The same document issued to the purchaser of one share of a tab. */
    static Receipt issueForShare(TenantId tenant, UUID tabShareId, UUID calculationSnapshotId, long sequenceNumber,
            boolean official, VatRegistration vatRegistration, String registeredName, String tradeName,
            String tin, String businessAddress, String branchCode, String birPermit, String invoiceSeries,
            String paymentMethod, ReceiptAmounts amounts, Instant issuedAt) {
        return row(tenant, null, tabShareId, calculationSnapshotId, sequenceNumber, official, vatRegistration,
                registeredName, tradeName, tin, businessAddress, branchCode, birPermit, invoiceSeries,
                paymentMethod, amounts, issuedAt);
    }

    private static Receipt row(TenantId tenant, UUID orderId, UUID tabShareId, UUID calculationSnapshotId,
            long sequenceNumber, boolean official, VatRegistration vatRegistration, String registeredName,
            String tradeName, String tin, String businessAddress, String branchCode, String birPermit,
            String invoiceSeries, String paymentMethod, ReceiptAmounts amounts, Instant issuedAt) {
        if ((orderId == null) == (tabShareId == null)) {
            throw new IllegalArgumentException("A receipt is issued for an order or a share, never both or neither");
        }
        Receipt receipt = new Receipt();
        receipt.id = UUID.randomUUID();
        receipt.restaurantId = tenant.value();
        receipt.orderId = orderId;
        receipt.tabShareId = tabShareId;
        receipt.calculationSnapshotId = calculationSnapshotId;
        receipt.sequenceNumber = sequenceNumber;
        receipt.receiptNumber = number(sequenceNumber);
        receipt.issuedAt = issuedAt;
        receipt.official = official;
        receipt.vatRegistration = vatRegistration;
        receipt.registeredName = registeredName;
        receipt.tradeName = tradeName;
        receipt.tin = tin;
        receipt.businessAddress = businessAddress;
        receipt.branchCode = branchCode;
        receipt.birPermit = birPermit;
        receipt.invoiceSeries = invoiceSeries;
        receipt.paymentMethod = paymentMethod;
        receipt.grossCentavos = amounts.grossCentavos();
        receipt.merchantDiscountCentavos = amounts.merchantDiscountCentavos();
        receipt.serviceChargeCentavos = amounts.serviceChargeCentavos();
        receipt.vatableSalesCentavos = amounts.vatableSalesCentavos();
        receipt.vatAmountCentavos = amounts.vatAmountCentavos();
        receipt.vatExemptSalesCentavos = amounts.vatExemptSalesCentavos();
        receipt.zeroRatedSalesCentavos = amounts.zeroRatedSalesCentavos();
        receipt.nonVatSalesCentavos = amounts.nonVatSalesCentavos();
        receipt.statutoryDiscountCentavos = amounts.statutoryDiscountCentavos();
        receipt.totalDueCentavos = amounts.totalDueCentavos();
        return receipt;
    }

    /** The printed form of one sequence number: ten digits, zero-padded, growing past 9999999999. */
    static String number(long sequenceNumber) {
        return NUMBER_FORMAT.formatted(sequenceNumber);
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getOrderId() {
        return orderId;
    }

    /** The share this receipt was issued for, or null when its subject is an order. */
    UUID getTabShareId() {
        return tabShareId;
    }

    UUID getCalculationSnapshotId() {
        return calculationSnapshotId;
    }

    long getSequenceNumber() {
        return sequenceNumber;
    }

    String getReceiptNumber() {
        return receiptNumber;
    }

    Instant getIssuedAt() {
        return issuedAt;
    }

    boolean isOfficial() {
        return official;
    }

    VatRegistration getVatRegistration() {
        return vatRegistration;
    }

    String getRegisteredName() {
        return registeredName;
    }

    String getTradeName() {
        return tradeName;
    }

    String getTin() {
        return tin;
    }

    String getBusinessAddress() {
        return businessAddress;
    }

    String getBranchCode() {
        return branchCode;
    }

    String getBirPermit() {
        return birPermit;
    }

    String getInvoiceSeries() {
        return invoiceSeries;
    }

    String getPaymentMethod() {
        return paymentMethod;
    }

    /** The frozen amount block, read back in the shape the credit notes are allocated against. */
    ReceiptAmounts amounts() {
        return new ReceiptAmounts(grossCentavos, merchantDiscountCentavos, serviceChargeCentavos,
                vatableSalesCentavos, vatAmountCentavos,
                vatExemptSalesCentavos, zeroRatedSalesCentavos, nonVatSalesCentavos, statutoryDiscountCentavos,
                totalDueCentavos);
    }
}
