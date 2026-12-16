package ph.quickdish.api.receipt;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.discount.StatutoryPolicy;
import ph.quickdish.api.tenant.VatRegistration;

/**
 * The BIR amount block of one receipt, computed as a pure function of the frozen calculation snapshot and the
 * frozen order lines. No I/O, no Spring, no current catalog or settings: a receipt re-read tomorrow reports the
 * sale exactly as it was charged.
 *
 * <p>For a VAT-registered restaurant the menu prices are VAT-inclusive, so the net of a VATable sale is
 * {@code gross / 1.12}: each line is divided at {@link #INTERMEDIATE_SCALE}, the parts are summed exactly and the
 * sum is rounded once, exactly as {@code StatutoryDiscountCalculator} does. The VAT amount is then the remainder by
 * subtraction rather than a second division, which is what keeps
 * {@code vatableSales + vatAmount = vatableGross} true to the centavo with no residue to allocate.
 *
 * <p>For a non-VAT restaurant there is no VAT in the prices at all: the four VAT classes are zero and the whole
 * sale is reported under non-VAT sales.
 *
 * <p>{@code totalDue = vatableSales + vatAmount + vatExemptSales + zeroRatedSales + nonVatSales
 * - statutoryDiscount} is an identity of the frozen calculation, not an approximation, so it is asserted here:
 * frozen rows that disagree with each other are a fault worth a 500, not a document that does not add up.
 *
 * <p>A service charge is reported <strong>inside</strong> those classes, not beside them. For a VAT-registered
 * restaurant it is part of gross receipts, so it joins the VATable amount and is divided with it, which is what
 * keeps {@code vatableSales + vatAmount = vatableGross} exact with no second rounding; for a non-VAT restaurant it
 * joins non-VAT sales. A Senior Citizen or PWD claim never reaches it — the claim applies to the goods sold, and
 * the service charge is not one of them — so its VAT stays even on a claimed order. {@code serviceChargeCentavos}
 * is carried as well so the document can print the line, and the identity above therefore holds unchanged.
 */
public record ReceiptAmounts(
        long grossCentavos,
        long merchantDiscountCentavos,
        long serviceChargeCentavos,
        long vatableSalesCentavos,
        long vatAmountCentavos,
        long vatExemptSalesCentavos,
        long zeroRatedSalesCentavos,
        long nonVatSalesCentavos,
        long statutoryDiscountCentavos,
        long totalDueCentavos) {

    /** The scale each line is divided at before the parts are summed and rounded once. */
    static final int INTERMEDIATE_SCALE = 6;

    public ReceiptAmounts {
        if (grossCentavos < 0 || merchantDiscountCentavos < 0 || serviceChargeCentavos < 0
                || vatableSalesCentavos < 0 || vatAmountCentavos < 0
                || vatExemptSalesCentavos < 0 || zeroRatedSalesCentavos < 0 || nonVatSalesCentavos < 0
                || statutoryDiscountCentavos < 0 || totalDueCentavos < 0) {
            throw new IllegalStateException("A receipt amount is negative");
        }
        if (serviceChargeCentavos > totalDueCentavos) {
            throw new IllegalStateException("A receipt's service charge is larger than the total it is part of");
        }
        long classes = vatableSalesCentavos + vatAmountCentavos + vatExemptSalesCentavos + zeroRatedSalesCentavos
                + nonVatSalesCentavos;
        if (totalDueCentavos != classes - statutoryDiscountCentavos) {
            throw new IllegalStateException("The receipt amounts do not reconcile to the charged total: classes="
                    + classes + " statutoryDiscount=" + statutoryDiscountCentavos + " total=" + totalDueCentavos);
        }
        if (nonVatSalesCentavos > 0 && (vatableSalesCentavos > 0 || vatAmountCentavos > 0
                || vatExemptSalesCentavos > 0 || zeroRatedSalesCentavos > 0)) {
            throw new IllegalStateException("A sale is either VAT-registered or non-VAT, never both");
        }
    }

    /**
     * The frozen calculation one receipt reports, in the shape this function needs.
     *
     * @param eligibleGrossCentavos what the statutory claim reached, before the VAT it removed
     * @param eligibleBaseCentavos the same lines net of that VAT
     * @param vatExemptCentavos the VAT the claim removed, which belongs to no sale class
     */
    public record Snapshot(
            VatRegistration vatRegistration,
            long grossCentavos,
            long merchantDiscountCentavos,
            long eligibleGrossCentavos,
            long eligibleBaseCentavos,
            long vatExemptCentavos,
            long statutoryDiscountCentavos,
            long payableCentavos,
            long serviceChargeCentavos) {

        /** A sale of a restaurant that charges no service charge, which is every sale before the feature. */
        public Snapshot(VatRegistration vatRegistration, long grossCentavos, long merchantDiscountCentavos,
                long eligibleGrossCentavos, long eligibleBaseCentavos, long vatExemptCentavos,
                long statutoryDiscountCentavos, long payableCentavos) {
            this(vatRegistration, grossCentavos, merchantDiscountCentavos, eligibleGrossCentavos,
                    eligibleBaseCentavos, vatExemptCentavos, statutoryDiscountCentavos, payableCentavos, 0);
        }

        public Snapshot {
            Objects.requireNonNull(vatRegistration, "vatRegistration");
            if (serviceChargeCentavos < 0) {
                throw new IllegalStateException("A service charge is never negative");
            }
        }

        /** What the diner was charged: the food and drink payable plus the service charge on it. */
        public long totalDueCentavos() {
            return Math.addExact(payableCentavos, serviceChargeCentavos);
        }

        /** The amount the statutory layer worked from: the catalog gross less the merchant promotions kept. */
        public long postPromotionGrossCentavos() {
            return Math.subtractExact(grossCentavos, merchantDiscountCentavos);
        }
    }

    /**
     * One line as the frozen calculation saw it.
     *
     * @param netCentavos the line's catalog amount less the merchant promotions the calculation kept on it
     * @param statutoryDiscountApplied whether the claim actually reached this line, which is not the same as the
     *        catalog's eligibility flag: a line a campaign added, a bundle line and a line a non-comparable
     *        campaign discounted are all out of the claim's reach
     */
    public record Line(long netCentavos, TaxTreatment taxTreatment, boolean statutoryDiscountApplied) {

        public Line {
            Objects.requireNonNull(taxTreatment, "taxTreatment");
        }
    }

    /**
     * The amount block of one sale.
     *
     * @throws IllegalStateException when the lines do not add up to the snapshot they were charged under, which
     *         can only mean the frozen rows disagree
     */
    public static ReceiptAmounts of(Snapshot snapshot, List<Line> lines) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(lines, "lines");
        long postPromotionGross = snapshot.postPromotionGrossCentavos();
        long net = 0;
        long eligibleNet = 0;
        for (Line line : lines) {
            net = Math.addExact(net, line.netCentavos());
            if (line.statutoryDiscountApplied()) {
                eligibleNet = Math.addExact(eligibleNet, line.netCentavos());
            }
        }
        require(net == postPromotionGross, "the receipt lines do not add up to the charged amount: lines=" + net
                + " charged=" + postPromotionGross);
        require(eligibleNet == snapshot.eligibleGrossCentavos(),
                "the lines the claim reached do not add up to the claimed amount: lines=" + eligibleNet
                        + " claimed=" + snapshot.eligibleGrossCentavos());

        if (!snapshot.vatRegistration().vatRegistered()) {
            require(snapshot.vatExemptCentavos() == 0, "a non-VAT sale cannot have had VAT removed from it");
            // There is no VAT in this restaurant's prices and none in its service charge, so the whole sale, the
            // charge included, is reported under non-VAT sales.
            return new ReceiptAmounts(snapshot.grossCentavos(), snapshot.merchantDiscountCentavos(),
                    snapshot.serviceChargeCentavos(), 0, 0, 0, 0,
                    Math.addExact(postPromotionGross, snapshot.serviceChargeCentavos()),
                    snapshot.statutoryDiscountCentavos(), snapshot.totalDueCentavos());
        }

        long vatableGross = 0;
        long vatExemptSales = 0;
        long zeroRatedSales = 0;
        long eligibleVatExempt = 0;
        long eligibleZeroRated = 0;
        BigDecimal exactVatableSales = BigDecimal.ZERO;
        for (Line line : lines) {
            if (line.statutoryDiscountApplied()) {
                // An eligible line keeps its own BIR class instead of collapsing into one: only its VATable part
                // moves, and it moves to VAT-exempt sales because the claim removed that line's VAT.
                switch (line.taxTreatment()) {
                    case VAT_EXEMPT -> eligibleVatExempt = Math.addExact(eligibleVatExempt, line.netCentavos());
                    case ZERO_RATED -> eligibleZeroRated = Math.addExact(eligibleZeroRated, line.netCentavos());
                    case VATABLE -> { /* reported through vatableBase below, net of the VAT the claim removed */ }
                }
                continue;
            }
            switch (line.taxTreatment()) {
                case VATABLE -> {
                    vatableGross = Math.addExact(vatableGross, line.netCentavos());
                    exactVatableSales = exactVatableSales.add(BigDecimal.valueOf(line.netCentavos())
                            .divide(StatutoryPolicy.VAT_MULTIPLIER, INTERMEDIATE_SCALE, RoundingMode.HALF_UP));
                }
                case VAT_EXEMPT -> vatExemptSales = Math.addExact(vatExemptSales, line.netCentavos());
                case ZERO_RATED -> zeroRatedSales = Math.addExact(zeroRatedSales, line.netCentavos());
            }
        }
        // The service charge is a VATable amount of this sale like any other, and it is added to the same exact
        // sum before the one rounding, so the VAT on the whole VATable amount is still the remainder by
        // subtraction. A claim never exempts it, so it is added here and not in the eligible branch above.
        long serviceCharge = snapshot.serviceChargeCentavos();
        if (serviceCharge > 0) {
            vatableGross = Math.addExact(vatableGross, serviceCharge);
            exactVatableSales = exactVatableSales.add(BigDecimal.valueOf(serviceCharge)
                    .divide(StatutoryPolicy.VAT_MULTIPLIER, INTERMEDIATE_SCALE, RoundingMode.HALF_UP));
        }
        long vatableBase = Math.subtractExact(
                Math.subtractExact(snapshot.eligibleBaseCentavos(), eligibleVatExempt), eligibleZeroRated);
        require(vatableBase >= 0, "the claimed base is smaller than the exempt lines it contains");
        long vatableSales = exactVatableSales.setScale(0, RoundingMode.HALF_UP).longValueExact();
        return new ReceiptAmounts(snapshot.grossCentavos(), snapshot.merchantDiscountCentavos(), serviceCharge,
                vatableSales,
                Math.subtractExact(vatableGross, vatableSales),
                Math.addExact(Math.addExact(vatExemptSales, eligibleVatExempt), vatableBase),
                Math.addExact(zeroRatedSales, eligibleZeroRated), 0, snapshot.statutoryDiscountCentavos(),
                snapshot.totalDueCentavos());
    }

    /**
     * The amount block of one credit note whose refund named the lines it took back: each refunded line is
     * classified by the class and the claim status of the line it came from, so a by-line refund of a zero-rated
     * dish credits zero-rated sales and nothing else.
     *
     * @param refund what the refund is made of, which the refund row itself froze
     * @param lines the refunded lines, weighted by what each took back
     */
    public static ReceiptAmounts creditNoteFromLines(VatRegistration registration, Refund refund,
            List<Line> lines) {
        Objects.requireNonNull(registration, "registration");
        Objects.requireNonNull(refund, "refund");
        if (!registration.vatRegistered()) {
            return nonVatCreditNote(refund);
        }
        // Each line's share of what went back, allocated cumulatively so the shares sum to it exactly.
        long base = refund.postPromotionGrossCentavos();
        long totalWeight = 0;
        for (Line line : lines) {
            totalWeight = Math.addExact(totalWeight, line.netCentavos());
        }
        long vatableGross = 0;
        long vatExemptSales = 0;
        long zeroRatedSales = 0;
        long eligibleVatExempt = 0;
        long eligibleZeroRated = 0;
        long eligibleVatable = 0;
        long cumulative = 0;
        long allocated = 0;
        BigDecimal exactVatableSales = BigDecimal.ZERO;
        for (Line line : lines) {
            cumulative = Math.addExact(cumulative, line.netCentavos());
            long upToHere = totalWeight == 0 ? 0 : allocate(base, cumulative, totalWeight);
            long share = Math.subtractExact(upToHere, allocated);
            allocated = upToHere;
            if (line.statutoryDiscountApplied()) {
                switch (line.taxTreatment()) {
                    case VAT_EXEMPT -> eligibleVatExempt = Math.addExact(eligibleVatExempt, share);
                    case ZERO_RATED -> eligibleZeroRated = Math.addExact(eligibleZeroRated, share);
                    case VATABLE -> eligibleVatable = Math.addExact(eligibleVatable, share);
                }
                continue;
            }
            switch (line.taxTreatment()) {
                case VATABLE -> {
                    vatableGross = Math.addExact(vatableGross, share);
                    exactVatableSales = exactVatableSales.add(BigDecimal.valueOf(share)
                            .divide(StatutoryPolicy.VAT_MULTIPLIER, INTERMEDIATE_SCALE, RoundingMode.HALF_UP));
                }
                case VAT_EXEMPT -> vatExemptSales = Math.addExact(vatExemptSales, share);
                case ZERO_RATED -> zeroRatedSales = Math.addExact(zeroRatedSales, share);
            }
        }
        // The service charge going back with this refund is credited to the same VATable amount it was reported
        // under, before the one rounding, exactly as the sale reports it.
        long serviceCharge = refund.serviceChargeCentavos();
        if (serviceCharge > 0) {
            vatableGross = Math.addExact(vatableGross, serviceCharge);
            exactVatableSales = exactVatableSales.add(BigDecimal.valueOf(serviceCharge)
                    .divide(StatutoryPolicy.VAT_MULTIPLIER, INTERMEDIATE_SCALE, RoundingMode.HALF_UP));
        }
        long vatableBase = Math.subtractExact(eligibleVatable, refund.vatExemptCentavos());
        require(vatableBase >= 0, "a credit note removes more VAT than its claimed lines carry");
        long vatableSales = exactVatableSales.setScale(0, RoundingMode.HALF_UP).longValueExact();
        return new ReceiptAmounts(refund.grossCentavos(), refund.merchantDiscountCentavos(), serviceCharge,
                vatableSales,
                Math.subtractExact(vatableGross, vatableSales),
                Math.addExact(Math.addExact(vatExemptSales, eligibleVatExempt), vatableBase),
                Math.addExact(zeroRatedSales, eligibleZeroRated), 0, refund.statutoryDiscountCentavos(),
                refund.amountCentavos());
    }

    /**
     * The amount block of a credit note whose refund named no line at all, which is every by-amount refund and
     * every full one: there are no refund-line rows to classify, so what went back is allocated across the
     * receipt's own class mix, cumulatively, so the parts sum to it exactly.
     */
    public static ReceiptAmounts creditNoteFromMix(VatRegistration registration, Refund refund,
            ReceiptAmounts receipt) {
        Objects.requireNonNull(registration, "registration");
        Objects.requireNonNull(refund, "refund");
        Objects.requireNonNull(receipt, "receipt");
        if (!registration.vatRegistered()) {
            return nonVatCreditNote(refund);
        }
        long credited = Math.subtractExact(refund.postPromotionGrossCentavos(), refund.vatExemptCentavos());
        long vatableGross = Math.addExact(receipt.vatableSalesCentavos(), receipt.vatAmountCentavos());
        long[] weights = {vatableGross, receipt.vatExemptSalesCentavos(), receipt.zeroRatedSalesCentavos()};
        long total = Math.addExact(Math.addExact(weights[0], weights[1]), weights[2]);
        long[] parts = new long[weights.length];
        long cumulative = 0;
        long allocated = 0;
        for (int index = 0; index < weights.length; index++) {
            cumulative = Math.addExact(cumulative, weights[index]);
            long upToHere = total == 0 ? 0 : allocate(credited, cumulative, total);
            parts[index] = Math.subtractExact(upToHere, allocated);
            allocated = upToHere;
        }
        // A receipt with no class at all to credit (nothing was sold VATable, exempt or zero-rated) cannot have a
        // refund with an amount: the frozen rows would disagree.
        require(total > 0 || credited == 0, "a credit note names classes the receipt does not have");
        // The service charge is not part of the class mix the food amount is spread over: it has one class of its
        // own on the sale, so it is credited straight back to the VATable amount instead of being allocated.
        long serviceCharge = refund.serviceChargeCentavos();
        long vatableCredited = Math.addExact(parts[0], serviceCharge);
        long vatableSales = BigDecimal.valueOf(vatableCredited)
                .divide(StatutoryPolicy.VAT_MULTIPLIER, INTERMEDIATE_SCALE, RoundingMode.HALF_UP)
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
        return new ReceiptAmounts(refund.grossCentavos(), refund.merchantDiscountCentavos(), serviceCharge,
                vatableSales,
                Math.subtractExact(vatableCredited, vatableSales), parts[1], parts[2], 0,
                refund.statutoryDiscountCentavos(), refund.amountCentavos());
    }

    /**
     * What one refund is made of, as the refund row froze it:
     * {@code amount = gross - merchantDiscount - vatExempt - statutoryDiscount}.
     */
    public record Refund(long amountCentavos, long grossCentavos, long merchantDiscountCentavos,
            long vatExemptCentavos, long statutoryDiscountCentavos, long serviceChargeCentavos) {

        /** A refund of an order that carried no service charge. */
        public Refund(long amountCentavos, long grossCentavos, long merchantDiscountCentavos,
                long vatExemptCentavos, long statutoryDiscountCentavos) {
            this(amountCentavos, grossCentavos, merchantDiscountCentavos, vatExemptCentavos,
                    statutoryDiscountCentavos, 0);
        }

        /** The post-promotion amount that went back, before the VAT a claim had removed from it. */
        public long postPromotionGrossCentavos() {
            return Math.subtractExact(grossCentavos, merchantDiscountCentavos);
        }
    }

    private static ReceiptAmounts nonVatCreditNote(Refund refund) {
        require(refund.vatExemptCentavos() == 0, "a non-VAT credit note cannot give VAT back");
        return new ReceiptAmounts(refund.grossCentavos(), refund.merchantDiscountCentavos(),
                refund.serviceChargeCentavos(), 0, 0, 0, 0,
                Math.addExact(refund.postPromotionGrossCentavos(), refund.serviceChargeCentavos()),
                refund.statutoryDiscountCentavos(), refund.amountCentavos());
    }

    /** The cumulative allocation the refund calculator uses, so parts never gain or lose a centavo in total. */
    private static long allocate(long amount, long cumulativeWeight, long totalWeight) {
        return BigDecimal.valueOf(amount).multiply(BigDecimal.valueOf(cumulativeWeight))
                .divide(BigDecimal.valueOf(totalWeight), 0, RoundingMode.HALF_UP).longValueExact();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
