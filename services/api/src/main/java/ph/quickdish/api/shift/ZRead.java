package ph.quickdish.api.shift;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;
import ph.quickdish.api.common.time.BusinessZone;
import ph.quickdish.api.receipt.ReceiptNotice;
import ph.quickdish.api.shift.ShiftViews.DrawerBlockView;
import ph.quickdish.api.shift.ShiftViews.ReadChannelsView;
import ph.quickdish.api.shift.ShiftViews.ReadDiscountsView;
import ph.quickdish.api.shift.ShiftViews.ReadOpenTabsView;
import ph.quickdish.api.shift.ShiftViews.ReadReceiptsView;
import ph.quickdish.api.shift.ShiftViews.ReadRefundsView;
import ph.quickdish.api.shift.ShiftViews.ReadSalesView;
import ph.quickdish.api.shift.ShiftViews.ReadTenderRowView;
import ph.quickdish.api.shift.ShiftViews.ReadTendersView;
import ph.quickdish.api.shift.ShiftViews.ReadVatView;
import ph.quickdish.api.shift.ShiftViews.ReadVoidsView;
import ph.quickdish.api.shift.ShiftViews.ReadWindowView;
import ph.quickdish.api.shift.ShiftViews.RegisterReadKind;
import ph.quickdish.api.shift.ShiftViews.RegisterReadView;
import ph.quickdish.api.shift.ShiftViews.ZReadGrandTotalView;

/**
 * One taken Z-read: the numbered, immutable document that closes a business date. Every column is
 * {@code updatable = false} and a trigger refuses an update or a delete, because a document that changes after it
 * is handed over is not a record.
 *
 * <p>Its figures are stored rather than recomputed on every read for the same reason a receipt's amounts are: the
 * rows behind them keep moving — a refund settles tomorrow against a sale from today — and a document whose
 * second reading contradicts its first is worse than no document. The window it covers is stated in instants, and
 * every settled row it counted carries its id, so "every settled peso belongs to exactly one Z-read" is a column a
 * query can check rather than an inference from two timestamps.
 */
@Entity
@Table(name = "z_reads")
class ZRead implements TenantScoped {

    @Id
    @Column(updatable = false)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    /** The restaurant's own Z number, gap-free and allocated once. It is also the reset counter. */
    @Column(name = "z_number", nullable = false, updatable = false)
    private long zNumber;

    @Column(name = "business_date", nullable = false, updatable = false)
    private LocalDate businessDate;

    @Column(name = "window_start_at", nullable = false, updatable = false)
    private Instant windowStartAt;

    @Column(name = "cutoff_at", nullable = false, updatable = false)
    private Instant cutoffAt;

    @Column(name = "taken_by", nullable = false, updatable = false)
    private UUID takenBy;

    @Column(name = "taken_at", nullable = false, updatable = false)
    private Instant takenAt;

    @Column(name = "client_request_id", nullable = false, updatable = false)
    private UUID clientRequestId;

    @Column(name = "sale_count", nullable = false, updatable = false)
    private int saleCount;

    @Column(name = "gross_centavos", nullable = false, updatable = false)
    private long grossCentavos;

    @Column(name = "merchant_discount_centavos", nullable = false, updatable = false)
    private long merchantDiscountCentavos;

    @Column(name = "statutory_discount_centavos", nullable = false, updatable = false)
    private long statutoryDiscountCentavos;

    @Column(name = "senior_discount_centavos", nullable = false, updatable = false)
    private long seniorDiscountCentavos;

    @Column(name = "pwd_discount_centavos", nullable = false, updatable = false)
    private long pwdDiscountCentavos;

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

    @Column(name = "receipted_sales_centavos", nullable = false, updatable = false)
    private long receiptedSalesCentavos;

    @Column(name = "refunded_centavos", nullable = false, updatable = false)
    private long refundedCentavos;

    /** Signed: a quiet morning after a busy night really does refund more than it sells. */
    @Column(name = "net_sales_centavos", nullable = false, updatable = false)
    private long netSalesCentavos;

    @Column(name = "refund_count", nullable = false, updatable = false)
    private int refundCount;

    @Column(name = "prior_period_refunded_centavos", nullable = false, updatable = false)
    private long priorPeriodRefundedCentavos;

    @Column(name = "void_count", nullable = false, updatable = false)
    private int voidCount;

    @Column(name = "cash_sales_centavos", nullable = false, updatable = false)
    private long cashSalesCentavos;

    @Column(name = "provider_sales_centavos", nullable = false, updatable = false)
    private long providerSalesCentavos;

    @Column(name = "tender_cash_centavos", nullable = false, updatable = false)
    private long tenderCashCentavos;

    @Column(name = "tender_card_centavos", nullable = false, updatable = false)
    private long tenderCardCentavos;

    @Column(name = "tender_gcash_centavos", nullable = false, updatable = false)
    private long tenderGcashCentavos;

    @Column(name = "tender_paymaya_centavos", nullable = false, updatable = false)
    private long tenderPaymayaCentavos;

    @Column(name = "tender_qrph_centavos", nullable = false, updatable = false)
    private long tenderQrphCentavos;

    @Column(name = "tender_cash_count", nullable = false, updatable = false)
    private int tenderCashCount;

    @Column(name = "tender_card_count", nullable = false, updatable = false)
    private int tenderCardCount;

    @Column(name = "tender_gcash_count", nullable = false, updatable = false)
    private int tenderGcashCount;

    @Column(name = "tender_paymaya_count", nullable = false, updatable = false)
    private int tenderPaymayaCount;

    @Column(name = "tender_qrph_count", nullable = false, updatable = false)
    private int tenderQrphCount;

    @Column(name = "channel_dine_in_qr_centavos", nullable = false, updatable = false)
    private long channelDineInQrCentavos;

    @Column(name = "channel_dine_in_staff_centavos", nullable = false, updatable = false)
    private long channelDineInStaffCentavos;

    @Column(name = "channel_takeout_centavos", nullable = false, updatable = false)
    private long channelTakeoutCentavos;

    @Column(name = "shift_count", nullable = false, updatable = false)
    private int shiftCount;

    @Column(name = "opening_float_centavos", nullable = false, updatable = false)
    private long openingFloatCentavos;

    @Column(name = "cash_refunded_centavos", nullable = false, updatable = false)
    private long cashRefundedCentavos;

    @Column(name = "paid_in_centavos", nullable = false, updatable = false)
    private long paidInCentavos;

    @Column(name = "paid_out_centavos", nullable = false, updatable = false)
    private long paidOutCentavos;

    @Column(name = "cash_expected_centavos", nullable = false, updatable = false)
    private long cashExpectedCentavos;

    @Column(name = "cash_counted_centavos", nullable = false, updatable = false)
    private long cashCountedCentavos;

    @Column(name = "cash_variance_centavos", nullable = false, updatable = false)
    private long cashVarianceCentavos;

    @Column(name = "unattributed_cash_count", nullable = false, updatable = false)
    private int unattributedCashCount;

    @Column(name = "unattributed_cash_centavos", nullable = false, updatable = false)
    private long unattributedCashCentavos;

    @Column(name = "receipt_count", nullable = false, updatable = false)
    private int receiptCount;

    @Column(name = "first_sequence_number", updatable = false)
    private Long firstSequenceNumber;

    @Column(name = "last_sequence_number", updatable = false)
    private Long lastSequenceNumber;

    @Column(name = "first_receipt_number", updatable = false, length = 20)
    private String firstReceiptNumber;

    @Column(name = "last_receipt_number", updatable = false, length = 20)
    private String lastReceiptNumber;

    @Column(name = "unreceipted_sale_count", nullable = false, updatable = false)
    private int unreceiptedSaleCount;

    @Column(name = "unreceipted_sales_centavos", nullable = false, updatable = false)
    private long unreceiptedSalesCentavos;

    @Column(name = "open_tab_count", nullable = false, updatable = false)
    private int openTabCount;

    @Column(name = "open_tab_unsettled_centavos", nullable = false, updatable = false)
    private long openTabUnsettledCentavos;

    @Column(name = "grand_total_gross_centavos", nullable = false, updatable = false)
    private long grandTotalGrossCentavos;

    @Column(name = "grand_total_net_centavos", nullable = false, updatable = false)
    private long grandTotalNetCentavos;

    protected ZRead() {
    }

    /**
     * The row one Z-read writes. Every figure comes from the document the service computed and asserted; nothing
     * is derived here, so the stored row and the response are the same numbers by construction.
     *
     * @param id allocated before the insert, because the attribution stamp names it first
     */
    static ZRead take(UUID id, TenantId tenant, long zNumber, LocalDate businessDate, UUID takenBy,
            UUID clientRequestId, Instant takenAt, RegisterReadView document, long grandTotalGrossCentavos,
            long grandTotalNetCentavos) {
        ZRead read = new ZRead();
        read.id = id;
        read.restaurantId = tenant.value();
        read.zNumber = zNumber;
        read.businessDate = businessDate;
        read.windowStartAt = document.window().startAt();
        read.cutoffAt = document.window().cutoffAt();
        read.takenBy = takenBy;
        read.takenAt = takenAt;
        read.clientRequestId = clientRequestId;

        ReadSalesView sales = document.sales();
        read.saleCount = Math.toIntExact(sales.saleCount());
        read.grossCentavos = sales.grossCentavos();
        read.serviceChargeCentavos = sales.serviceChargeCentavos();
        read.receiptedSalesCentavos = sales.receiptedSalesCentavos();
        read.refundedCentavos = sales.refundedCentavos();
        read.netSalesCentavos = sales.netSalesCentavos();

        ReadDiscountsView discounts = document.discounts();
        read.merchantDiscountCentavos = discounts.merchantDiscountCentavos();
        read.statutoryDiscountCentavos = discounts.statutoryDiscountCentavos();
        read.seniorDiscountCentavos = discounts.seniorDiscountCentavos();
        read.pwdDiscountCentavos = discounts.pwdDiscountCentavos();

        ReadVatView vat = document.vat();
        read.vatableSalesCentavos = vat.vatableSalesCentavos();
        read.vatAmountCentavos = vat.vatAmountCentavos();
        read.vatExemptSalesCentavos = vat.vatExemptSalesCentavos();
        read.zeroRatedSalesCentavos = vat.zeroRatedSalesCentavos();
        read.nonVatSalesCentavos = vat.nonVatSalesCentavos();

        ReadRefundsView refunds = document.refunds();
        read.refundCount = Math.toIntExact(refunds.refundCount());
        read.priorPeriodRefundedCentavos = refunds.priorPeriodRefundedCentavos();
        read.voidCount = Math.toIntExact(document.voids().voidCount());

        ReadTendersView tenders = document.tenders();
        read.cashSalesCentavos = tenders.cashCentavos();
        read.providerSalesCentavos = tenders.providerCentavos();
        read.tenderCashCentavos = tenderAmount(tenders, "cash");
        read.tenderCardCentavos = tenderAmount(tenders, "card");
        read.tenderGcashCentavos = tenderAmount(tenders, "gcash");
        read.tenderPaymayaCentavos = tenderAmount(tenders, "paymaya");
        read.tenderQrphCentavos = tenderAmount(tenders, "qrph");
        read.tenderCashCount = Math.toIntExact(tenderCount(tenders, "cash"));
        read.tenderCardCount = Math.toIntExact(tenderCount(tenders, "card"));
        read.tenderGcashCount = Math.toIntExact(tenderCount(tenders, "gcash"));
        read.tenderPaymayaCount = Math.toIntExact(tenderCount(tenders, "paymaya"));
        read.tenderQrphCount = Math.toIntExact(tenderCount(tenders, "qrph"));

        ReadChannelsView channels = document.channels();
        read.channelDineInQrCentavos = channels.dineInQrCentavos();
        read.channelDineInStaffCentavos = channels.dineInStaffCentavos();
        read.channelTakeoutCentavos = channels.takeoutCentavos();

        DrawerBlockView drawer = document.drawer();
        read.shiftCount = Math.toIntExact(drawer.shiftCount());
        read.openingFloatCentavos = drawer.openingFloatCentavos();
        read.cashRefundedCentavos = drawer.cashRefundedCentavos();
        read.paidInCentavos = drawer.paidInCentavos();
        read.paidOutCentavos = drawer.paidOutCentavos();
        read.cashExpectedCentavos = drawer.expectedCentavos();
        read.cashCountedCentavos = drawer.countedCentavos() == null ? 0L : drawer.countedCentavos();
        read.cashVarianceCentavos = Math.subtractExact(read.cashCountedCentavos, read.cashExpectedCentavos);
        read.unattributedCashCount = Math.toIntExact(drawer.unattributedCashCount());
        read.unattributedCashCentavos = drawer.unattributedCashCentavos();

        ReadReceiptsView receipts = document.receipts();
        read.receiptCount = Math.toIntExact(receipts.receiptCount());
        read.firstSequenceNumber = receipts.firstSequenceNumber();
        read.lastSequenceNumber = receipts.lastSequenceNumber();
        read.firstReceiptNumber = receipts.firstReceiptNumber();
        read.lastReceiptNumber = receipts.lastReceiptNumber();
        read.unreceiptedSaleCount = Math.toIntExact(receipts.unreceiptedSaleCount());
        read.unreceiptedSalesCentavos = receipts.unreceiptedSalesCentavos();

        ReadOpenTabsView openTabs = document.openTabs();
        read.openTabCount = Math.toIntExact(openTabs.openTabCount());
        read.openTabUnsettledCentavos = openTabs.unsettledCentavos();

        read.grandTotalGrossCentavos = grandTotalGrossCentavos;
        read.grandTotalNetCentavos = grandTotalNetCentavos;
        return read;
    }

    /** The document exactly as it was taken, rebuilt from the stored figures and from nothing else. */
    RegisterReadView document(ShiftViews.ShiftActor takenByActor) {
        return new RegisterReadView(RegisterReadKind.Z, null,
                new ReadWindowView(windowStartAt, cutoffAt, BusinessZone.NAME),
                new ReadSalesView(saleCount, grossCentavos, serviceChargeCentavos, receiptedSalesCentavos,
                        refundedCentavos, netSalesCentavos),
                new ReadDiscountsView(merchantDiscountCentavos, statutoryDiscountCentavos, seniorDiscountCentavos,
                        pwdDiscountCentavos),
                new ReadVatView(vatableSalesCentavos, vatAmountCentavos, vatExemptSalesCentavos,
                        zeroRatedSalesCentavos, nonVatSalesCentavos),
                new ReadTendersView(List.of(
                        new ReadTenderRowView("cash", tenderCashCount, tenderCashCentavos),
                        new ReadTenderRowView("card", tenderCardCount, tenderCardCentavos),
                        new ReadTenderRowView("gcash", tenderGcashCount, tenderGcashCentavos),
                        new ReadTenderRowView("paymaya", tenderPaymayaCount, tenderPaymayaCentavos),
                        new ReadTenderRowView("qrph", tenderQrphCount, tenderQrphCentavos)),
                        cashSalesCentavos, providerSalesCentavos),
                new ReadChannelsView(channelDineInQrCentavos, channelDineInStaffCentavos, channelTakeoutCentavos),
                new ReadRefundsView(refundCount, refundedCentavos, priorPeriodRefundedCentavos),
                new ReadVoidsView(voidCount),
                new DrawerBlockView(openingFloatCentavos, cashSalesCentavos, tenderCashCount,
                        cashRefundedCentavos, paidInCentavos, paidOutCentavos, cashExpectedCentavos,
                        cashCountedCentavos, cashVarianceCentavos,
                        CashDrawerPolicy.withinTolerance(cashVarianceCentavos),
                        // The stored row holds no approval flag, and it must not: an approval given after the
                        // read would make the document's second reading disagree with its first. What this states
                        // is whether the window's drawer needed one at all; whether a manager gave it is a fact
                        // about a shift, and the shift list is where it is tracked and chased.
                        CashDrawerPolicy.withinTolerance(cashVarianceCentavos),
                        CashDrawerPolicy.TOLERANCE_CENTAVOS, shiftCount, unattributedCashCount,
                        unattributedCashCentavos),
                new ReadReceiptsView(receiptCount, firstSequenceNumber, lastSequenceNumber, firstReceiptNumber,
                        lastReceiptNumber, unreceiptedSaleCount, unreceiptedSalesCentavos),
                new ReadOpenTabsView(openTabCount, openTabUnsettledCentavos), takenByActor, takenAt,
                ReceiptNotice.NOTICE, ShiftViews.CURRENCY);
    }

    ZReadGrandTotalView grandTotal() {
        return new ZReadGrandTotalView(grandTotalGrossCentavos, grandTotalNetCentavos);
    }

    private static long tenderAmount(ReadTendersView tenders, String method) {
        return tenders.rows().stream()
                .filter(row -> row.method().equals(method))
                .mapToLong(ReadTenderRowView::amountCentavos)
                .findFirst()
                .orElse(0L);
    }

    private static long tenderCount(ReadTendersView tenders, String method) {
        return tenders.rows().stream()
                .filter(row -> row.method().equals(method))
                .mapToLong(ReadTenderRowView::count)
                .findFirst()
                .orElse(0L);
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    long getZNumber() {
        return zNumber;
    }

    LocalDate getBusinessDate() {
        return businessDate;
    }

    Instant getCutoffAt() {
        return cutoffAt;
    }

    UUID getTakenBy() {
        return takenBy;
    }

    long getGrossCentavos() {
        return grossCentavos;
    }

    long getNetSalesCentavos() {
        return netSalesCentavos;
    }

    long getGrandTotalGrossCentavos() {
        return grandTotalGrossCentavos;
    }

    long getGrandTotalNetCentavos() {
        return grandTotalNetCentavos;
    }

    long getReceiptCount() {
        return receiptCount;
    }
}
