package ph.quickdish.api.receipt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.ordering.PublicOrderView;
import ph.quickdish.api.payment.OrderPaymentQuery;
import ph.quickdish.api.payment.OrderPaymentQuery.PaidPayment;
import ph.quickdish.api.payment.OrderRefundQuery;
import ph.quickdish.api.payment.OrderRefundViews;
import ph.quickdish.api.payment.RefundLineQuery;
import ph.quickdish.api.payment.RefundMode;
import ph.quickdish.api.payment.RefundStatus;
import ph.quickdish.api.promotion.PromotionApplicationService;
import ph.quickdish.api.receipt.ReceiptQuery.ChargedOrder;
import ph.quickdish.api.receipt.ReceiptQuery.SoldLine;
import ph.quickdish.api.receipt.ReceiptViews.AmountsView;
import ph.quickdish.api.receipt.ReceiptViews.CreditNoteLineView;
import ph.quickdish.api.receipt.ReceiptViews.CreditNoteView;
import ph.quickdish.api.receipt.ReceiptViews.LineView;
import ph.quickdish.api.receipt.ReceiptViews.OrderView;
import ph.quickdish.api.receipt.ReceiptViews.PaymentView;
import ph.quickdish.api.receipt.ReceiptViews.PrintView;
import ph.quickdish.api.receipt.ReceiptViews.PromotionView;
import ph.quickdish.api.receipt.ReceiptViews.ReceiptView;
import ph.quickdish.api.receipt.ReceiptViews.RestaurantView;
import ph.quickdish.api.receipt.ReceiptViews.StaffReceiptView;
import ph.quickdish.api.receipt.ReceiptViews.StatutoryDiscountView;
import ph.quickdish.api.receipt.ReceiptViews.TenderView;
import ph.quickdish.api.tenant.TaxSettings;
import ph.quickdish.api.tenant.VatRegistration;

/**
 * Renders one issued receipt. The number, the legal identity and the amounts come from the frozen receipt row; the
 * lines, the modifiers, the promotions, the claim's current state and the credit notes are read from rows that are
 * themselves append-only, so nothing is duplicated into a second schema and nothing is repriced against today's
 * settings.
 */
@Service
class ReceiptDocuments {

    private static final String CURRENCY = "PHP";

    private final ReceiptQuery query;
    private final ReceiptPrintRepository prints;
    private final RefundLineQuery refundLines;
    private final OrderRefundQuery refunds;
    private final PromotionApplicationService promotions;
    private final StatutoryDiscountService claims;
    private final OrderPaymentQuery payments;

    ReceiptDocuments(ReceiptQuery query, ReceiptPrintRepository prints, RefundLineQuery refundLines,
            OrderRefundQuery refunds, PromotionApplicationService promotions, StatutoryDiscountService claims,
            OrderPaymentQuery payments) {
        this.payments = payments;
        this.query = query;
        this.prints = prints;
        this.refundLines = refundLines;
        this.refunds = refunds;
        this.promotions = promotions;
        this.claims = claims;
    }

    /** The diner's document: everything the restaurant owes the holder of this order, and nothing of theirs. */
    @Transactional(readOnly = true)
    public ReceiptView render(TenantId tenant, Receipt receipt, PaidPayment payment) {
        return document(tenant, receipt, payment);
    }

    /**
     * The same document with the print trail, whether this copy is a reprint, and the claim holder's name, which is
     * decrypted through the discount feature that owns the cipher and appears on no diner-facing body.
     */
    @Transactional(readOnly = true)
    public StaffReceiptView renderForStaff(TenantId tenant, Receipt receipt, PaidPayment payment) {
        ReceiptView document = document(tenant, receipt, payment);
        List<PrintView> recorded = prints
                .findByRestaurantIdAndReceiptIdOrderByPrintedAtDesc(tenant.value(), receipt.getId())
                .stream()
                .map(PrintView::of)
                .toList();
        String customerName = claims.findForOrder(tenant, receipt.getOrderId())
                .map(StatutoryDiscountService.ClaimView::customerName)
                .orElse(null);
        return new StaffReceiptView(receipt.getId(), document, customerName, recorded, !recorded.isEmpty());
    }

    /** One share's document, as the diner who paid it reads it. */
    @Transactional(readOnly = true)
    public ReceiptView renderShare(TenantId tenant, Receipt receipt, PaidPayment payment) {
        return shareDocument(tenant, receipt, payment);
    }

    /** The same document with the claim holder's name and the print trail, which is the staff copy. */
    @Transactional(readOnly = true)
    public StaffReceiptView renderShareForStaff(TenantId tenant, Receipt receipt, PaidPayment payment) {
        ReceiptView document = shareDocument(tenant, receipt, payment);
        List<PrintView> recorded = prints
                .findByRestaurantIdAndReceiptIdOrderByPrintedAtDesc(tenant.value(), receipt.getId())
                .stream()
                .map(PrintView::of)
                .toList();
        String customerName = claims.findForShare(tenant, receipt.getTabShareId())
                .map(StatutoryDiscountService.ClaimView::customerName)
                .orElse(null);
        return new StaffReceiptView(receipt.getId(), document, customerName, recorded, !recorded.isEmpty());
    }

    /**
     * One share's receipt. The lines are this payer's own parts of the rounds, which on an even split are their
     * 1/N portions; the rest of the bill is deliberately absent, because printing it with amounts would read as a
     * second sale of the same food.
     */
    private ReceiptView shareDocument(TenantId tenant, Receipt receipt, PaidPayment payment) {
        Objects.requireNonNull(receipt, "receipt");
        Objects.requireNonNull(payment, "payment");
        UUID shareId = receipt.getTabShareId();
        ReceiptQuery.ChargedShare share = query.chargedShare(tenant, shareId)
                .orElseThrow(() -> new IllegalStateException("An issued share receipt has no charged calculation"));
        List<SoldLine> lines = query.shareLines(tenant, shareId);
        ReceiptAmounts amounts = receipt.amounts();
        long refunded = refunds.totalsForShare(tenant, shareId).refundedCentavos();
        return new ReceiptView(receipt.getReceiptNumber(), receipt.getIssuedAt(), receipt.isOfficial(),
                ReceiptNotice.NOTICE, restaurant(receipt),
                new OrderView(share.documentNumber(), share.openedAt(), share.tableLabel(), share.chairLabel(),
                        null, null),
                new PaymentView(receipt.getPaymentMethod(), payment.settledAt(), payment.maskedProviderId(),
                        payment.tenderedCentavos(), payment.changeCentavos()),
                tenders(payments.paidTendersOfShare(tenant, shareId)),
                AmountsView.of(amounts, refunded), lines(lines, Map.of(), Map.of()),
                shareStatutoryDiscount(tenant, shareId, share, amounts), List.of(),
                shareCreditNotes(tenant, shareId, receipt), CURRENCY);
    }

    /** The claim block of a share, present only when the claim actually priced it. */
    private StatutoryDiscountView shareStatutoryDiscount(TenantId tenant, UUID shareId,
            ReceiptQuery.ChargedShare share, ReceiptAmounts amounts) {
        if (share.snapshot().eligibleGrossCentavos() == 0) {
            return null;
        }
        return query.shareClaim(tenant, shareId)
                .map(claim -> new StatutoryDiscountView(claim.type(), claim.status(), claim.maskedIdReference(),
                        claim.idType(), share.snapshot().vatExemptCentavos(),
                        amounts.statutoryDiscountCentavos()))
                .orElse(null);
    }

    /**
     * One entry per refund of this share that moved or may still move money, oldest first. Every share refund is
     * priced by amount, so each note is classified against the receipt's own class mix rather than against lines.
     */
    private List<CreditNoteView> shareCreditNotes(TenantId tenant, UUID shareId, Receipt receipt) {
        List<OrderRefundViews.Refund> newestFirst = refunds.refundsForShare(tenant, shareId);
        if (newestFirst.isEmpty()) {
            return List.of();
        }
        VatRegistration registration = receipt.getVatRegistration();
        List<CreditNoteView> notes = new ArrayList<>(newestFirst.size());
        int ordinal = 0;
        for (int index = newestFirst.size() - 1; index >= 0; index--) {
            OrderRefundViews.Refund refund = newestFirst.get(index);
            ordinal++;
            if (refund.status() == RefundStatus.FAILED) {
                continue;
            }
            ReceiptAmounts.Refund components = new ReceiptAmounts.Refund(refund.amountCentavos(),
                    refund.grossCentavos(), refund.merchantDiscountCentavos(), refund.vatExemptCentavos(),
                    refund.statutoryDiscountCentavos(), refund.serviceChargeCentavos());
            ReceiptAmounts classes = ReceiptAmounts.creditNoteFromMix(registration, components,
                    receipt.amounts());
            notes.add(new CreditNoteView(receipt.getReceiptNumber() + "-CN" + ordinal, refund.id(),
                    refund.createdAt(), refund.reasonCode(), refund.amountCentavos(), refund.grossCentavos(),
                    refund.merchantDiscountCentavos(), refund.serviceChargeCentavos(),
                    classes.vatableSalesCentavos(), classes.vatAmountCentavos(),
                    classes.vatExemptSalesCentavos(), classes.zeroRatedSalesCentavos(),
                    classes.nonVatSalesCentavos(), refund.statutoryDiscountCentavos(), refund.status(),
                    List.of()));
        }
        return List.copyOf(notes);
    }

    /** Whether a print of this receipt was already recorded, which is what makes the next copy a reprint. */
    @Transactional(readOnly = true)
    public boolean printed(TenantId tenant, UUID receiptId) {
        return prints.existsByRestaurantIdAndReceiptId(tenant.value(), receiptId);
    }

    private ReceiptView document(TenantId tenant, Receipt receipt, PaidPayment payment) {
        Objects.requireNonNull(receipt, "receipt");
        Objects.requireNonNull(payment, "payment");
        UUID orderId = receipt.getOrderId();
        ChargedOrder order = query.chargedOrder(tenant, orderId)
                .orElseThrow(() -> new IllegalStateException("An issued receipt has no charged calculation"));
        List<SoldLine> lines = query.soldLines(tenant, orderId);
        Map<UUID, List<PublicOrderView.Modifier>> modifiers = query.modifiers(tenant, orderId);
        Map<UUID, Integer> cancelled = refundLines.cancelledQuantities(tenant, orderId);
        ReceiptAmounts amounts = receipt.amounts();
        long refunded = refunds.totalsForOrder(tenant, orderId).refundedCentavos();

        return new ReceiptView(receipt.getReceiptNumber(), receipt.getIssuedAt(), receipt.isOfficial(),
                ReceiptNotice.NOTICE, restaurant(receipt),
                new OrderView(order.orderNumber(), order.placedAt(), order.tableLabel(), order.chairLabel(),
                        order.status(), order.cancelledAt()),
                new PaymentView(receipt.getPaymentMethod(), payment.settledAt(), payment.maskedProviderId(),
                        payment.tenderedCentavos(), payment.changeCentavos()),
                tenders(payments.paidTendersOfOrder(tenant, orderId)),
                AmountsView.of(amounts, refunded), lines(lines, modifiers, cancelled),
                statutoryDiscount(tenant, orderId, order, amounts),
                promotions.findForOrder(tenant, orderId).stream()
                        .map(promotion -> new PromotionView(promotion.name(), promotion.type(),
                                promotion.discountCentavos(), promotion.granted()))
                        .toList(),
                creditNotes(tenant, orderId, receipt, order, lines), CURRENCY);
    }

    static RestaurantView restaurant(Receipt receipt) {
        // The TIN is rendered from the digits the receipt froze, by the one rule that renders it anywhere.
        TaxSettings frozen = new TaxSettings(receipt.getVatRegistration(), receipt.getRegisteredName(),
                receipt.getTin(), receipt.getBusinessAddress(), receipt.getBranchCode(), receipt.getBirPermit(),
                receipt.getInvoiceSeries(), receipt.getBirPermitNumber(), null,
                receipt.getBirPermitValidUntil(), receipt.getBirMin(), receipt.getBirSerialNumber(),
                receipt.getBirAccreditationNumber(), receipt.getSeriesPrefix(), TaxSettings.SERIES_MIN, null);
        return new RestaurantView(receipt.getRegisteredName(), receipt.getTradeName(), frozen.formattedTin(),
                receipt.getBusinessAddress(), receipt.getBranchCode(), receipt.getBirPermit(),
                receipt.getInvoiceSeries(), receipt.getBirPermitNumber(), receipt.getBirMin(),
                receipt.getBirSerialNumber(), receipt.getBirAccreditationNumber(),
                receipt.getBirPermitValidUntil(), receipt.getSeriesPrefix(), receipt.getVatRegistration());
    }

    /**
     * Every tender that settled this sale, oldest first, each with its own amount, method, tender and change. An
     * undivided sale has exactly one, which is why nothing a diner has ever been handed changes: the block simply
     * repeats what the payment line above already says.
     */
    private static List<TenderView> tenders(List<PaidPayment> settled) {
        return settled.stream()
                // paidTenders answers newest first, because "the payment of this sale" is the last one that
                // settled it. A receipt reads the other way: the order the money was handed over in.
                .sorted(Comparator.comparing(PaidPayment::settledAt))
                .map(tender -> new TenderView(tender.method(), tender.amountCentavos(),
                        tender.tenderedCentavos(), tender.changeCentavos(), tender.settledAt()))
                .toList();
    }

    private static List<LineView> lines(List<SoldLine> lines,
            Map<UUID, List<PublicOrderView.Modifier>> modifiers, Map<UUID, Integer> cancelled) {
        List<LineView> views = new ArrayList<>(lines.size());
        for (SoldLine line : lines) {
            views.add(new LineView(line.name(), line.quantity(), line.unitPriceCentavos(),
                    line.lineTotalCentavos(), line.merchantDiscountCentavos(), line.netLineTotalCentavos(),
                    line.taxTreatment(), line.statutoryDiscountEligible(),
                    cancelled.getOrDefault(line.orderItemId(), 0), line.promotionLabel(), line.bundleLabel(),
                    List.copyOf(modifiers.getOrDefault(line.orderItemId(), List.of()))));
        }
        return List.copyOf(views);
    }

    /**
     * The claim block, present only when the claim actually priced the order: a rejected claim, and one whose
     * merchant alternative was the better price, granted nothing, so there is no statutory discount to state.
     */
    private StatutoryDiscountView statutoryDiscount(TenantId tenant, UUID orderId, ChargedOrder order,
            ReceiptAmounts amounts) {
        if (order.snapshot().eligibleGrossCentavos() == 0) {
            return null;
        }
        return query.claim(tenant, orderId)
                .map(claim -> new StatutoryDiscountView(claim.type(), claim.status(), claim.maskedIdReference(),
                        claim.idType(), order.snapshot().vatExemptCentavos(),
                        amounts.statutoryDiscountCentavos()))
                .orElse(null);
    }

    /**
     * One entry per refund that moved or may still move money, oldest first. The ordinal runs over every refund
     * row of the order whatever its status, so {@code -CN2} keeps naming the same refund after a later one fails;
     * a refund the provider refused is left out entirely, because printing it would state money went back that did
     * not.
     */
    private List<CreditNoteView> creditNotes(TenantId tenant, UUID orderId, Receipt receipt, ChargedOrder order,
            List<SoldLine> lines) {
        List<OrderRefundViews.Refund> newestFirst = refunds.refundsForOrder(tenant, orderId);
        if (newestFirst.isEmpty()) {
            return List.of();
        }
        Map<UUID, SoldLine> byOrderItem = new HashMap<>();
        lines.forEach(line -> byOrderItem.put(line.orderItemId(), line));
        boolean claimPriced = order.snapshot().eligibleGrossCentavos() > 0;
        VatRegistration registration = receipt.getVatRegistration();
        List<CreditNoteView> notes = new ArrayList<>(newestFirst.size());
        int ordinal = 0;
        for (int index = newestFirst.size() - 1; index >= 0; index--) {
            OrderRefundViews.Refund refund = newestFirst.get(index);
            ordinal++;
            if (refund.status() == RefundStatus.FAILED) {
                continue;
            }
            ReceiptAmounts.Refund components = new ReceiptAmounts.Refund(refund.amountCentavos(),
                    refund.grossCentavos(), refund.merchantDiscountCentavos(), refund.vatExemptCentavos(),
                    refund.statutoryDiscountCentavos(), refund.serviceChargeCentavos());
            boolean byLine = refund.mode() == RefundMode.LINES && !refund.lines().isEmpty();
            ReceiptAmounts classes = byLine
                    ? ReceiptAmounts.creditNoteFromLines(registration, components,
                            creditedLines(refund, byOrderItem, claimPriced))
                    : ReceiptAmounts.creditNoteFromMix(registration, components, receipt.amounts());
            notes.add(new CreditNoteView(receipt.getReceiptNumber() + "-CN" + ordinal, refund.id(),
                    refund.createdAt(), refund.reasonCode(), refund.amountCentavos(), refund.grossCentavos(),
                    refund.merchantDiscountCentavos(), refund.serviceChargeCentavos(),
                    classes.vatableSalesCentavos(),
                    classes.vatAmountCentavos(), classes.vatExemptSalesCentavos(),
                    classes.zeroRatedSalesCentavos(), classes.nonVatSalesCentavos(),
                    refund.statutoryDiscountCentavos(), refund.status(),
                    byLine ? refund.lines().stream()
                            .map(line -> new CreditNoteLineView(line.name(), line.quantity(),
                                    line.amountCentavos()))
                            .toList()
                            : List.of()));
        }
        return List.copyOf(notes);
    }

    /** The refunded lines weighted by what each took back, classified by the line they came from. */
    private static List<ReceiptAmounts.Line> creditedLines(OrderRefundViews.Refund refund,
            Map<UUID, SoldLine> byOrderItem, boolean claimPriced) {
        List<ReceiptAmounts.Line> credited = new ArrayList<>(refund.lines().size());
        for (OrderRefundViews.Line line : refund.lines()) {
            SoldLine sold = byOrderItem.get(line.orderItemId());
            if (sold == null) {
                throw new IllegalStateException("A refund line names a line the order does not have");
            }
            credited.add(new ReceiptAmounts.Line(line.grossCentavos(), sold.taxTreatment(),
                    claimPriced && sold.claimReachable()));
        }
        return List.copyOf(credited);
    }
}
