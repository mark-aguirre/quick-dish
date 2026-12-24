package ph.quickdish.api.shift;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.receipt.ReceiptViews.RestaurantView;

/**
 * The shift and register-read response bodies. Immutable, never an entity. No body carries a restaurant id, a
 * diner name, an ID reference, a token, a storage key or an unmasked provider reference, and every amount is whole
 * PHP centavos.
 *
 * <p>The X-read and the Z-read render through the same {@link RegisterReadView} blocks, computed by the same query
 * over different windows, so the two documents can never disagree about what a figure means. Both print
 * {@code notice}, the standing sentence that this product itself is not BIR-accredited, because a page headed
 * Z-READ is the one most likely to be filed.
 */
public final class ShiftViews {

    /** Every amount in this feature is in this currency; the field exists so a client never has to assume. */
    static final String CURRENCY = "PHP";

    private ShiftViews() {
    }

    /** A staff member named on a shift or a read, by the name the console shows. Nothing else of the account. */
    public record ShiftActor(UUID id, String displayName) {
    }

    /**
     * One named drawer of the restaurant.
     *
     * @param openShiftId the shift trading on it right now, or null. A register with one cannot be retired, and
     *        the partial unique index makes it at most one
     */
    public record RegisterView(UUID id, String name, boolean active, Instant createdAt, UUID openShiftId) {
    }

    /** Every register of the restaurant, by name. Unpaginated: a restaurant has a handful of drawers. */
    public record RegisterListView(List<RegisterView> items) {
    }

    /** One recorded drawer movement. It can never be changed or removed; a mistake is reversed by its opposite. */
    public record CashMovementView(UUID id, CashMovementKind kind, long amountCentavos,
            CashMovementReason reasonCode, String note, ShiftActor actor, ShiftActor approvedBy,
            Instant recordedAt, String currency) {
    }

    /**
     * What has moved through the drawer so far, as a cashier can see it while trading. It carries no expected
     * total and no variance: the count is blind, and those two figures appear only once a count is submitted.
     */
    public record LiveDrawerView(long openingFloatCentavos, long cashSalesCentavos, long cashSaleCount,
            long cashRefundedCentavos, long paidInCentavos, long paidOutCentavos) {
    }

    /**
     * The drawer as a read or a close states it: the same movements, plus what the server expected, what was
     * counted and the difference.
     *
     * @param expectedCentavos the float plus cash sales less cash refunds plus paid-in less paid-out. Signed,
     *        because refunds and paid-outs can exceed what came in
     * @param varianceApproved true when no approval is needed or a manager has approved it; false is a recorded
     *        variance still waiting for one, which every later read repeats until it is approved
     * @param unattributedCashCount cash payments and cash refunds in the window that carry no shift at all. Zero
     *        on a healthy restaurant; anything above zero is money the variance cannot explain
     */
    public record DrawerBlockView(long openingFloatCentavos, long cashSalesCentavos, long cashSaleCount,
            long cashRefundedCentavos, long paidInCentavos, long paidOutCentavos, long expectedCentavos,
            Long countedCentavos, Long varianceCentavos, Boolean withinTolerance, boolean varianceApproved,
            long toleranceCentavos, long shiftCount, long unattributedCashCount,
            long unattributedCashCentavos) {

        LiveDrawerView live() {
            return new LiveDrawerView(openingFloatCentavos, cashSalesCentavos, cashSaleCount,
                    cashRefundedCentavos, paidInCentavos, paidOutCentavos);
        }
    }

    /**
     * One shift and its drawer record. An open shift carries no count, no expected amount and no variance, because
     * none of them exists yet, which is what keeps the count blind.
     */
    public record ShiftView(UUID id, UUID registerId, String registerName, LocalDate businessDate,
            ShiftStatus status, ShiftActor openedBy, Instant openedAt, long openingFloatCentavos,
            ShiftActor closedBy, Instant closedAt, Long countedCentavos, Long expectedCentavos,
            Long varianceCentavos, Boolean withinTolerance, boolean varianceApproved,
            ShiftActor varianceApprovedBy, Instant varianceApprovedAt, String closeNote,
            List<CashMovementView> movements, String currency) {
    }

    /**
     * The closed shift with the drawer arithmetic spelled out. This is the first response that states the expected
     * total, which is the whole point of a blind count.
     */
    public record ShiftCloseView(UUID id, UUID registerId, String registerName, LocalDate businessDate,
            ShiftStatus status, ShiftActor openedBy, Instant openedAt, long openingFloatCentavos,
            ShiftActor closedBy, Instant closedAt, Long countedCentavos, Long expectedCentavos,
            Long varianceCentavos, Boolean withinTolerance, boolean varianceApproved,
            ShiftActor varianceApprovedBy, Instant varianceApprovedAt, String closeNote,
            List<CashMovementView> movements, DrawerBlockView drawer, String currency) {

        static ShiftCloseView of(ShiftView shift, DrawerBlockView drawer) {
            return new ShiftCloseView(shift.id(), shift.registerId(), shift.registerName(), shift.businessDate(),
                    shift.status(), shift.openedBy(), shift.openedAt(), shift.openingFloatCentavos(),
                    shift.closedBy(), shift.closedAt(), shift.countedCentavos(), shift.expectedCentavos(),
                    shift.varianceCentavos(), shift.withinTolerance(), shift.varianceApproved(),
                    shift.varianceApprovedBy(), shift.varianceApprovedAt(), shift.closeNote(), shift.movements(),
                    drawer, CURRENCY);
        }
    }

    /** The open shift as the counter screen shows it, with nothing a blind count could be typed against. */
    public record CurrentShiftView(ShiftView shift, LiveDrawerView drawer) {
    }

    public record ShiftPageView(List<ShiftView> items, int page, int size, long totalElements, int totalPages) {
    }

    /**
     * The instants a document covers, half-open: a sale settled exactly at {@code cutoffAt} belongs to the next
     * read, so two consecutive Z-reads meet with no gap and no overlap.
     */
    public record ReadWindowView(Instant startAt, Instant cutoffAt, String timeZone) {
    }

    /**
     * Three sales figures, not one. {@code receiptedSalesCentavos} is the sum of the window's frozen receipt
     * totals and is never negative; {@code refundedCentavos} is what settled back in the window and is never
     * negative; {@code netSalesCentavos} is their difference and may be negative, which a quiet morning after a
     * busy night really does produce.
     */
    public record ReadSalesView(long saleCount, long grossCentavos, long serviceChargeCentavos,
            long receiptedSalesCentavos, long refundedCentavos, long netSalesCentavos) {
    }

    public record ReadDiscountsView(long merchantDiscountCentavos, long statutoryDiscountCentavos,
            long seniorDiscountCentavos, long pwdDiscountCentavos) {
    }

    /**
     * The five classes, summed from the frozen receipts of the window's sales and never recomputed here, so a read
     * can never disagree with a receipt in a diner's hand.
     */
    public record ReadVatView(long vatableSalesCentavos, long vatAmountCentavos, long vatExemptSalesCentavos,
            long zeroRatedSalesCentavos, long nonVatSalesCentavos) {
    }

    /** What arrived on one rail, in the window. */
    public record ReadTenderRowView(String method, long count, long amountCentavos) {
    }

    /**
     * Sales per tender, with the split a drawer count cares about: cash is what should be in the drawer, and
     * everything else reached a payment provider instead.
     */
    public record ReadTendersView(List<ReadTenderRowView> rows, long cashCentavos, long providerCentavos) {
    }

    public record ReadChannelsView(long dineInQrCentavos, long dineInStaffCentavos, long takeoutCentavos) {
    }

    /**
     * What went back in the window, whenever the sale it reverses was made.
     *
     * @param priorPeriodRefundedCentavos the part reversing a sale settled before this window opened. It is named
     *        rather than footnoted, because it is what lets an owner reconcile a read whose refunds exceed its
     *        sales
     */
    public record ReadRefundsView(long refundCount, long refundedCentavos, long priorPeriodRefundedCentavos) {
    }

    /** Staff acts that unmade a sale in the window, counted by when the act was performed. */
    public record ReadVoidsView(long voidCount) {
    }

    /**
     * The invoice numbers the window issued. The first and the last are the numbers as they were printed, prefix
     * included; the document states them and the count and does not claim they are contiguous, because a number is
     * allocated in issue order.
     *
     * @param unreceiptedSaleCount settled sales with no receipt, which a Z-read tries to issue before it computes
     *        anything. Normally zero; anything above it is in the sales figures and in none of the VAT classes,
     *        which is why it is stated instead of hidden
     */
    public record ReadReceiptsView(long receiptCount, Long firstSequenceNumber, Long lastSequenceNumber,
            String firstReceiptNumber, String lastReceiptNumber, long unreceiptedSaleCount,
            long unreceiptedSalesCentavos) {
    }

    /** A memo, not revenue: tables still eating at closing time. None of their money is in any figure above. */
    public record ReadOpenTabsView(long openTabCount, long unsettledCentavos) {
    }

    /** Which document this is: an X-read of one drawer, or the numbered Z-read that closes a business date. */
    public enum RegisterReadKind {
        X,
        Z
    }

    /**
     * The register document both reads render.
     *
     * @param shiftId the shift an X-read covers; null on a Z-read, which covers a window rather than a drawer
     * @param notice the fixed sentence printed on every copy, stating that QuickDish itself is not BIR-accredited
     */
    public record RegisterReadView(RegisterReadKind kind, UUID shiftId, ReadWindowView window,
            ReadSalesView sales, ReadDiscountsView discounts, ReadVatView vat, ReadTendersView tenders,
            ReadChannelsView channels, ReadRefundsView refunds, ReadVoidsView voids, DrawerBlockView drawer,
            ReadReceiptsView receipts, ReadOpenTabsView openTabs, ShiftActor takenBy, Instant takenAt,
            String notice, String currency) {
    }

    /** The accumulated totals a register prints: this read's figures added to every earlier read's. */
    public record ZReadGrandTotalView(long grossCentavos, long netCentavos) {
    }

    /**
     * The stored Z-read: the shared document plus its number, the business date it locked, the accumulated grand
     * total and the restaurant's legal identity. None of it can ever change.
     *
     * @param official true once the restaurant has entered its permit details, exactly as on a receipt. It says
     *        nothing about this product's own accreditation, which {@code notice} states plainly
     */
    public record ZReadView(RegisterReadKind kind, UUID shiftId, ReadWindowView window, ReadSalesView sales,
            ReadDiscountsView discounts, ReadVatView vat, ReadTendersView tenders, ReadChannelsView channels,
            ReadRefundsView refunds, ReadVoidsView voids, DrawerBlockView drawer, ReadReceiptsView receipts,
            ReadOpenTabsView openTabs, ShiftActor takenBy, Instant takenAt, String notice, String currency,
            UUID zReadId, long zNumber, LocalDate businessDate, ZReadGrandTotalView grandTotal,
            RestaurantView restaurant, boolean official) {

        static ZReadView of(RegisterReadView document, UUID zReadId, long zNumber, LocalDate businessDate,
                ZReadGrandTotalView grandTotal, RestaurantView restaurant, boolean official) {
            return new ZReadView(document.kind(), document.shiftId(), document.window(), document.sales(),
                    document.discounts(), document.vat(), document.tenders(), document.channels(),
                    document.refunds(), document.voids(), document.drawer(), document.receipts(),
                    document.openTabs(), document.takenBy(), document.takenAt(), document.notice(),
                    document.currency(), zReadId, zNumber, businessDate, grandTotal, restaurant, official);
        }
    }

    public record ZReadPageView(List<ZReadView> items, int page, int size, long totalElements, int totalPages) {
    }
}
