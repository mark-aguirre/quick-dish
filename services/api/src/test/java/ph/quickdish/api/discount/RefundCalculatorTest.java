package ph.quickdish.api.discount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.discount.RefundCalculator.RefundComponents;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;

/**
 * The refund money arithmetic: the five worked examples of §6.4, the telescoping property D7 rests on, the frozen
 * classification of D44 in both its halves, the per-line money rule, the per-line adjustment clamp, the no-claim
 * path and the D45 self-check.
 *
 * <p>No database and no Spring: the calculator is pure, so every money rule here is provable by loop rather than
 * by example, which is the whole reason the design put the arithmetic in one place.
 */
class RefundCalculatorTest {

    private final BestEligibleDiscountSelector selector = new BestEligibleDiscountSelector();
    private final RefundCalculator calculator = new RefundCalculator(selector);

    // ----------------------------------------------------------------------------- the five worked examples

    @Test
    void workedExample1APlainOrderWithOneLineRefunded() {
        // 2 x Pork sisig at P250.00 and 1 x Iced tea at P60.00, no promotion and no claim.
        RefundFacts facts = RefundFacts.order().line(2, 50_000).line(1, 6_000);
        OrderFacts order = facts.build();
        StatutoryCalculation charged = charged(order, null, DiscountSelectionOption.MERCHANT);
        assertThat(charged.grossCentavos()).isEqualTo(56_000);
        assertThat(charged.payableCentavos()).isEqualTo(56_000);

        RefundComponents refund = line(order, charged, charged, null, DiscountSelectionOption.MERCHANT,
                Map.of(0, 1, 1, 1));

        assertThat(refund.grossCentavos()).isEqualTo(25_000);
        assertThat(refund.merchantDiscountCentavos()).isZero();
        assertThat(refund.vatExemptCentavos()).isZero();
        assertThat(refund.statutoryDiscountCentavos()).isZero();
        assertThat(refund.amountCentavos()).isEqualTo(25_000);
        assertThat(refund.remainder().grossCentavos()).isEqualTo(31_000);
        assertThat(refund.remainder().payableCentavos()).isEqualTo(31_000);
    }

    @Test
    void workedExample2AVerifiedSeniorClaimWithOneLineRefunded() {
        // 2 x Chicken adobo at P200.00 and 1 x Soft drink at P50.00, all VATable and all eligible.
        RefundFacts facts = RefundFacts.order().line(2, 40_000).line(1, 5_000);
        OrderFacts order = facts.build();
        StatutoryCalculation charged = charged(order, StatutoryClaimType.SENIOR_CITIZEN,
                DiscountSelectionOption.STATUTORY);
        assertThat(charged.grossCentavos()).isEqualTo(45_000);
        assertThat(charged.eligibleBaseCentavos()).isEqualTo(40_179);
        assertThat(charged.vatExemptCentavos()).isEqualTo(4_821);
        assertThat(charged.discountCentavos()).isEqualTo(8_036);
        assertThat(charged.payableCentavos()).isEqualTo(32_143);

        RefundComponents refund = line(order, charged, charged, StatutoryClaimType.SENIOR_CITIZEN,
                DiscountSelectionOption.STATUTORY, Map.of(0, 1, 1, 1));

        assertThat(refund.remainder().eligibleBaseCentavos()).isEqualTo(22_321);
        assertThat(refund.remainder().vatExemptCentavos()).isEqualTo(2_679);
        assertThat(refund.remainder().discountCentavos()).isEqualTo(4_464);
        assertThat(refund.remainder().payableCentavos()).isEqualTo(17_857);
        assertThat(refund.grossCentavos()).isEqualTo(20_000);
        assertThat(refund.merchantDiscountCentavos()).isZero();
        assertThat(refund.vatExemptCentavos()).isEqualTo(2_142);
        assertThat(refund.statutoryDiscountCentavos()).isEqualTo(3_572);
        assertThat(refund.amountCentavos()).isEqualTo(14_286);
        // The refund row's own identity, and the figure a senior would have paid for that dish alone.
        assertThat(refund.grossCentavos() - refund.vatExemptCentavos() - refund.statutoryDiscountCentavos())
                .isEqualTo(refund.amountCentavos());
    }

    @Test
    void workedExample3APromotionWithTheMerchantOptionGrantedAndAnAmountRefund() {
        // 3 x Pancit at P150.00 with an automatic 10% deal, the merchant option granted.
        RefundFacts facts = RefundFacts.order().line(3, 45_000)
                .application(1, PromotionType.PERCENTAGE, Map.of(0, 4_500L));
        OrderFacts order = facts.build();
        StatutoryCalculation charged = charged(order, StatutoryClaimType.SENIOR_CITIZEN,
                DiscountSelectionOption.MERCHANT);
        assertThat(charged.grossCentavos()).isEqualTo(45_000);
        assertThat(charged.merchantDiscountCentavos()).isEqualTo(4_500);
        assertThat(charged.postPromotionGrossCentavos()).isEqualTo(40_500);
        assertThat(charged.payableCentavos()).isEqualTo(40_500);

        RefundComponents refund = amount(order, charged, charged, StatutoryClaimType.SENIOR_CITIZEN,
                DiscountSelectionOption.MERCHANT, 10_000);

        assertThat(refund.merchantDiscountCentavos()).isEqualTo(1_111);
        assertThat(refund.vatExemptCentavos()).isZero();
        assertThat(refund.statutoryDiscountCentavos()).isZero();
        assertThat(refund.grossCentavos()).isEqualTo(11_111);
        assertThat(refund.amountCentavos()).isEqualTo(10_000);
        assertThat(refund.remainder().grossCentavos()).isEqualTo(33_889);
        assertThat(refund.remainder().merchantDiscountCentavos()).isEqualTo(3_389);
        assertThat(refund.remainder().postPromotionGrossCentavos()).isEqualTo(30_500);
        assertThat(refund.remainder().payableCentavos()).isEqualTo(30_500);
    }

    @Test
    void workedExample4TwoRefundsNeverOverRefundOrDrift() {
        RefundFacts facts = RefundFacts.order().line(2, 40_000).line(1, 5_000);
        OrderFacts order = facts.build();
        StatutoryClaimType claim = StatutoryClaimType.SENIOR_CITIZEN;
        DiscountSelectionOption option = DiscountSelectionOption.STATUTORY;
        StatutoryCalculation charged = charged(order, claim, option);

        // Split one: one adobo, then a cancel refunding the rest.
        RefundComponents first = line(order, charged, charged, claim, option, Map.of(0, 1, 1, 1));
        RefundComponents cancel = amount(order, charged, first.remainder(), claim, option,
                first.remainder().payableCentavos());
        assertThat(first.amountCentavos() + cancel.amountCentavos()).isEqualTo(charged.payableCentavos());
        assertThat(cancel.amountCentavos()).isEqualTo(17_857);
        assertThat(cancel.remainder().payableCentavos()).isZero();
        assertThat(cancel.remainder().grossCentavos()).isZero();

        // Split two: one adobo at a time, then the drink.
        RefundComponents adoboOne = line(order, charged, charged, claim, option, Map.of(0, 1, 1, 1));
        RefundComponents adoboTwo = line(order, charged, adoboOne.remainder(), claim, option, Map.of(0, 0, 1, 1));
        RefundComponents drink = amount(order, charged, adoboTwo.remainder(), claim, option,
                adoboTwo.remainder().payableCentavos());
        assertThat(adoboOne.amountCentavos()).isEqualTo(14_286);
        assertThat(adoboTwo.amountCentavos()).isEqualTo(14_286);
        assertThat(drink.amountCentavos()).isEqualTo(3_571);
        assertThat(adoboOne.amountCentavos() + adoboTwo.amountCentavos() + drink.amountCentavos())
                .isEqualTo(32_143);
        assertThat(adoboTwo.remainder().payableCentavos()).isEqualTo(3_571);
        assertThat(drink.remainder().payableCentavos()).isZero();
    }

    @Test
    void workedExample5AFreeRewardLineComputesZeroAndAThinLineComputesItsOwnSmallAmount() {
        // "Buy two coffees, get a biscuit free": the biscuit line's share of the payable is zero.
        RefundFacts facts = RefundFacts.order().line(2, 20_000).rewardLine(1, 5_000)
                .application(1, PromotionType.FREE_ITEM, Map.of(1, 5_000L));
        OrderFacts order = facts.build();
        StatutoryCalculation charged = charged(order, null, DiscountSelectionOption.MERCHANT);

        RefundComponents biscuit = line(order, charged, charged, null, DiscountSelectionOption.MERCHANT,
                Map.of(0, 2, 1, 0));

        assertThat(biscuit.amountCentavos()).isZero();
        assertThat(biscuit.grossCentavos()).isEqualTo(5_000);
        assertThat(biscuit.merchantDiscountCentavos()).isEqualTo(5_000);
        assertThat(biscuit.remainder().payableCentavos()).isEqualTo(charged.payableCentavos());

        // A 99% voucher leaves one line worth 60 centavos of payable, which the service then refuses as too small.
        RefundFacts thin = RefundFacts.order().line(1, 6_000)
                .application(1, PromotionType.PERCENTAGE, Map.of(0, 5_940L));
        OrderFacts thinOrder = thin.build();
        StatutoryCalculation thinCharged = charged(thinOrder, null, DiscountSelectionOption.MERCHANT);
        assertThat(thinCharged.payableCentavos()).isEqualTo(60);

        RefundComponents refund = line(thinOrder, thinCharged, thinCharged, null,
                DiscountSelectionOption.MERCHANT, Map.of(0, 0));

        assertThat(refund.amountCentavos()).isEqualTo(60);
    }

    // -------------------------------------------------------------- the allocation and the telescoping rule

    @Test
    void refundingEveryLineYieldsAZeroRemainderAndAnAmountEqualToThePayable() {
        for (OrderFacts order : fiveOrderShapes()) {
            StatutoryClaimType claim = claimOf(order);
            DiscountSelectionOption option = optionOf(order);
            StatutoryCalculation charged = charged(order, claim, option);

            RefundComponents refund = line(order, charged, charged, claim, option, nothingLeft(order));

            assertThat(refund.remainder().payableCentavos()).isZero();
            assertThat(refund.remainder().grossCentavos()).isZero();
            assertThat(refund.remainder().merchantDiscountCentavos()).isZero();
            assertThat(refund.remainder().vatExemptCentavos()).isZero();
            assertThat(refund.remainder().discountCentavos()).isZero();
            assertThat(refund.amountCentavos()).isEqualTo(charged.payableCentavos());
        }
    }

    @Test
    void aFullRefundTakesEveryComponentExactlyWithNoRoundingAnywhere() {
        for (OrderFacts order : fiveOrderShapes()) {
            StatutoryClaimType claim = claimOf(order);
            DiscountSelectionOption option = optionOf(order);
            StatutoryCalculation charged = charged(order, claim, option);

            RefundComponents refund = amount(order, charged, charged, claim, option,
                    charged.payableCentavos());

            assertThat(refund.amountCentavos()).isEqualTo(charged.payableCentavos());
            assertThat(refund.grossCentavos()).isEqualTo(charged.grossCentavos());
            assertThat(refund.merchantDiscountCentavos()).isEqualTo(charged.merchantDiscountCentavos());
            assertThat(refund.vatExemptCentavos()).isEqualTo(charged.vatExemptCentavos());
            assertThat(refund.statutoryDiscountCentavos()).isEqualTo(charged.discountCentavos());
        }
    }

    @Test
    void splittingARefundNeverChangesTheTotalHoweverTheUnitsAreOrdered() {
        RefundFacts facts = RefundFacts.order().line(3, 60_000).line(2, 30_000).line(1, 5_000);
        OrderFacts order = facts.build();
        StatutoryClaimType claim = StatutoryClaimType.PWD;
        DiscountSelectionOption option = DiscountSelectionOption.STATUTORY;
        StatutoryCalculation charged = charged(order, claim, option);

        long oneAtATime = 0;
        StatutoryCalculation previous = charged;
        Map<Integer, Integer> left = new LinkedHashMap<>(Map.of(0, 3, 1, 2, 2, 1));
        for (int position : List.of(0, 0, 0, 1, 1, 2)) {
            left.put(position, left.get(position) - 1);
            RefundComponents refund = line(order, charged, previous, claim, option, Map.copyOf(left));
            oneAtATime += refund.amountCentavos();
            previous = refund.remainder();
        }

        assertThat(oneAtATime).isEqualTo(charged.payableCentavos());
        assertThat(previous.payableCentavos()).isZero();
    }

    // ----------------------------------------------------------- the amount mode's identities, over a loop

    @Test
    void theAmountModeIdentitiesHoldForEveryAmountFromTheMinimumToThePayable() {
        RefundFacts facts = RefundFacts.order()
                .line(2, 40_000)
                .line(1, 5_000, TaxTreatment.VAT_EXEMPT, true)
                .line(1, 3_000, TaxTreatment.VATABLE, false)
                .application(1, PromotionType.PERCENTAGE, Map.of(2, 300L));
        OrderFacts order = facts.build();
        StatutoryClaimType claim = StatutoryClaimType.SENIOR_CITIZEN;
        DiscountSelectionOption option = DiscountSelectionOption.STATUTORY;
        StatutoryCalculation charged = charged(order, claim, option);
        assertThat(charged.payableCentavos()).isGreaterThan(1_000);

        for (long value = 100; value <= charged.payableCentavos(); value++) {
            RefundComponents refund = amount(order, charged, charged, claim, option, value);
            StatutoryCalculation remainder = refund.remainder();

            assertThat(refund.amountCentavos()).as("amount %d", value).isEqualTo(value);
            assertThat(remainder.payableCentavos()).isEqualTo(charged.payableCentavos() - value);
            // The two identities no check constraint covers.
            assertThat(remainder.vatExemptCentavos()).as("vat_exempt identity at %d", value)
                    .isEqualTo(remainder.eligibleGrossCentavos() - remainder.eligibleBaseCentavos());
            assertThat(remainder.eligibleBaseCentavos()).as("eligible_base at %d", value)
                    .isGreaterThanOrEqualTo(0);
            // The refund's own identity, which order_refunds_components_reconcile enforces in the database.
            assertThat(refund.grossCentavos() - refund.merchantDiscountCentavos() - refund.vatExemptCentavos()
                    - refund.statutoryDiscountCentavos()).as("components reconcile at %d", value)
                    .isEqualTo(refund.amountCentavos());
            // The deliberate non-identity: discount telescopes rather than being re-derived from the new base.
            assertThat(remainder.discountCentavos()).as("discount telescopes at %d", value)
                    .isEqualTo(charged.discountCentavos() - refund.statutoryDiscountCentavos());
        }
    }

    @Test
    void theStatutoryDiscountIsNotReDerivedFromTheNewBaseEvenWhereThatWouldDifferByACentavo() {
        RefundFacts facts = RefundFacts.order().line(1, 10_001);
        OrderFacts order = facts.build();
        StatutoryClaimType claim = StatutoryClaimType.SENIOR_CITIZEN;
        DiscountSelectionOption option = DiscountSelectionOption.STATUTORY;
        StatutoryCalculation charged = charged(order, claim, option);

        boolean sawADifference = false;
        for (long value = 100; value <= charged.payableCentavos(); value++) {
            StatutoryCalculation remainder = amount(order, charged, charged, claim, option, value).remainder();
            long reDerived = java.math.BigDecimal.valueOf(remainder.eligibleBaseCentavos())
                    .multiply(StatutoryPolicy.DISCOUNT_RATE)
                    .setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
            if (reDerived != remainder.discountCentavos()) {
                sawADifference = true;
            }
            assertThat(remainder.vatExemptCentavos())
                    .isEqualTo(remainder.eligibleGrossCentavos() - remainder.eligibleBaseCentavos());
        }

        // If this ever stops being true the loop above is no longer proving anything about D7.
        assertThat(sawADifference).as("the re-derived discount differs somewhere, which is why D7 subtracts")
                .isTrue();
    }

    @Test
    void anAmountOutsideTheRemainingPayableIsRefusedBeforeAnythingIsComputed() {
        RefundFacts facts = RefundFacts.order().line(1, 10_000);
        OrderFacts order = facts.build();
        StatutoryCalculation charged = charged(order, null, DiscountSelectionOption.MERCHANT);

        assertThatThrownBy(() -> amount(order, charged, charged, null, DiscountSelectionOption.MERCHANT,
                charged.payableCentavos() + 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> amount(order, charged, charged, null, DiscountSelectionOption.MERCHANT, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aRefundIsPricedByItsLinesOrByItsAmountAndNeverByBothOrNeither() {
        RefundFacts facts = RefundFacts.order().line(1, 10_000);
        OrderFacts order = facts.build();
        StatutoryCalculation charged = charged(order, null, DiscountSelectionOption.MERCHANT);

        assertThatThrownBy(() -> calculator.price(order, charged, charged, null,
                DiscountSelectionOption.MERCHANT, Map.of(RefundFacts.lineId(0), 0), 100L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> calculator.price(order, charged, charged, null,
                DiscountSelectionOption.MERCHANT, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aLineModeRefundStatesTheUnitsLeftOnEveryLineAndOnlyWithinWhatWasSold() {
        RefundFacts facts = RefundFacts.order().line(2, 20_000).line(1, 5_000);
        OrderFacts order = facts.build();
        StatutoryCalculation charged = charged(order, null, DiscountSelectionOption.MERCHANT);

        assertThatThrownBy(() -> line(order, charged, charged, null, DiscountSelectionOption.MERCHANT,
                Map.of(0, 1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> line(order, charged, charged, null, DiscountSelectionOption.MERCHANT,
                Map.of(0, 3, 1, 1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> line(order, charged, charged, null, DiscountSelectionOption.MERCHANT,
                Map.of(0, -1, 1, 1))).isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------- the frozen classification (D44)

    @Test
    void theFrozenClassificationRefundsTheDishAtWhatTheDinerPaidForItRatherThanMore() {
        // A P1.00 beer that is not eligible and a P2.00 adobo that is, one automatic 10% application, a verified
        // Senior claim with the statutory option selected, so the application is superseded.
        RefundFacts facts = RefundFacts.order()
                .line(1, 100, TaxTreatment.VATABLE, false)
                .line(1, 200, TaxTreatment.VATABLE, true)
                .application(1, PromotionType.PERCENTAGE, Map.of(0, 10L, 1, 20L));
        OrderFacts order = facts.build();
        StatutoryClaimType claim = StatutoryClaimType.SENIOR_CITIZEN;
        DiscountSelectionOption option = DiscountSelectionOption.STATUTORY;
        StatutoryCalculation charged = charged(order, claim, option);
        assertThat(charged.grossCentavos()).isEqualTo(300);
        assertThat(charged.merchantDiscountCentavos()).isZero();
        assertThat(charged.eligibleGrossCentavos()).isEqualTo(200);
        assertThat(charged.eligibleBaseCentavos()).isEqualTo(179);
        assertThat(charged.vatExemptCentavos()).isEqualTo(21);
        assertThat(charged.discountCentavos()).isEqualTo(36);
        assertThat(charged.payableCentavos()).isEqualTo(243);

        RefundComponents refund = line(order, charged, charged, claim, option, Map.of(0, 1, 1, 0));

        // 143, which is 200 - 21 - 36: exactly what the diner paid for that dish. Not 153.
        assertThat(refund.amountCentavos()).isEqualTo(143);
        assertThat(refund.merchantDiscountCentavos()).isZero();
        assertThat(refund.grossCentavos()).isEqualTo(200);
        assertThat(refund.vatExemptCentavos()).isEqualTo(21);
        assertThat(refund.statutoryDiscountCentavos()).isEqualTo(36);
        assertThat(refund.remainder().grossCentavos()).isEqualTo(100);
        assertThat(refund.remainder().merchantDiscountCentavos()).isZero();
        assertThat(refund.remainder().payableCentavos()).isEqualTo(100);
    }

    @Test
    void theSameOrderRefundedTheOtherWayRoundStillTotalsThePayment() {
        RefundFacts facts = RefundFacts.order()
                .line(1, 100, TaxTreatment.VATABLE, false)
                .line(1, 200, TaxTreatment.VATABLE, true)
                .application(1, PromotionType.PERCENTAGE, Map.of(0, 10L, 1, 20L));
        OrderFacts order = facts.build();
        StatutoryClaimType claim = StatutoryClaimType.SENIOR_CITIZEN;
        DiscountSelectionOption option = DiscountSelectionOption.STATUTORY;
        StatutoryCalculation charged = charged(order, claim, option);

        RefundComponents beerFirst = line(order, charged, charged, claim, option, Map.of(0, 0, 1, 1));
        RefundComponents adoboSecond = line(order, charged, beerFirst.remainder(), claim, option,
                Map.of(0, 0, 1, 0));

        assertThat(beerFirst.amountCentavos()).isEqualTo(100);
        assertThat(beerFirst.amountCentavos() + adoboSecond.amountCentavos())
                .isEqualTo(charged.payableCentavos());
        assertThat(adoboSecond.remainder().payableCentavos()).isZero();
    }

    @Test
    void theOnlyEligibleLineRefundedInTwoStepsSumsToWhatThatLineCost() {
        RefundFacts facts = RefundFacts.order()
                .line(1, 100, TaxTreatment.VATABLE, false)
                .line(2, 400, TaxTreatment.VATABLE, true)
                .application(1, PromotionType.PERCENTAGE, Map.of(0, 10L, 1, 40L));
        OrderFacts order = facts.build();
        StatutoryClaimType claim = StatutoryClaimType.SENIOR_CITIZEN;
        DiscountSelectionOption option = DiscountSelectionOption.STATUTORY;
        StatutoryCalculation charged = charged(order, claim, option);
        long lineCost = charged.payableCentavos() - 100;

        RefundComponents first = line(order, charged, charged, claim, option, Map.of(0, 1, 1, 1));
        RefundComponents second = line(order, charged, first.remainder(), claim, option, Map.of(0, 1, 1, 0));

        assertThat(first.amountCentavos() + second.amountCentavos()).isEqualTo(lineCost);
        assertThat(second.remainder().payableCentavos()).isEqualTo(100);
    }

    @Test
    void theRecomputedHalfOfTheClassificationNeverBuildsANegativeLineGross() {
        // A VATable eligible P3.00 line and a non-eligible P1.00 line under one comparable 10% application whose
        // only adjustment lands on the non-eligible line, so that application is kept rather than superseded.
        RefundFacts facts = RefundFacts.order()
                .line(1, 300, TaxTreatment.VATABLE, true)
                .line(1, 100, TaxTreatment.VATABLE, false)
                .application(1, PromotionType.PERCENTAGE, Map.of(1, 10L));
        OrderFacts order = facts.build();
        StatutoryClaimType claim = StatutoryClaimType.SENIOR_CITIZEN;
        DiscountSelectionOption option = DiscountSelectionOption.STATUTORY;
        StatutoryCalculation charged = charged(order, claim, option);
        assertThat(charged.merchantDiscountCentavos()).isEqualTo(10);

        // Refunding the non-eligible line in full scales its line total to zero. A frozen keptByLine would still
        // say 10 and hand the calculator a line gross of -10.
        RefundComponents refund = line(order, charged, charged, claim, option, Map.of(0, 1, 1, 0));

        assertThat(refund.merchantDiscountCentavos()).isEqualTo(10);
        assertThat(refund.grossCentavos()).isEqualTo(100);
        assertThat(refund.amountCentavos()).isEqualTo(90);
        assertThat(refund.remainder().merchantDiscountCentavos()).isZero();
        assertThat(refund.remainder().grossCentavos()).isEqualTo(300);
        assertEveryComponentIsNonNegativeAndWithin(refund, charged);
    }

    @Test
    void everyRefundComponentIsNonNegativeAndNoLargerThanThePreviousSnapshotOverEveryFixture() {
        for (OrderFacts order : fiveOrderShapes()) {
            StatutoryClaimType claim = claimOf(order);
            DiscountSelectionOption option = optionOf(order);
            StatutoryCalculation charged = charged(order, claim, option);
            StatutoryCalculation previous = charged;
            Map<Integer, Integer> left = new LinkedHashMap<>(order.keys().quantityByPosition());

            for (Map.Entry<Integer, Integer> entry : order.keys().quantityByPosition().entrySet()) {
                for (int unit = 0; unit < entry.getValue(); unit++) {
                    left.put(entry.getKey(), left.get(entry.getKey()) - 1);
                    RefundComponents refund = line(order, charged, previous, claim, option, Map.copyOf(left));
                    assertEveryComponentIsNonNegativeAndWithin(refund, previous);
                    previous = refund.remainder();
                }
            }
            assertThat(previous.payableCentavos()).isZero();
        }
    }

    // ------------------------------------------------------------------------- the per-line money (§6.4)

    @Test
    void thePerLineAmountsSumToTheRefundsOwnAmountExactlyOverEverySplit() {
        List<List<Long>> shapes = List.of(
                List.of(25_000L, 6_000L),
                List.of(1L, 1L, 1L),
                List.of(14_286L, 14_285L, 3L),
                List.of(0L, 7_000L, 0L, 3_000L),
                List.of(999_983L, 17L));

        for (List<Long> gross : shapes) {
            long total = gross.stream().mapToLong(Long::longValue).sum();
            for (long value = 0; value <= Math.min(total, 2_000); value++) {
                List<Long> amounts = RefundCalculator.lineAmountCentavos(value, gross);
                assertThat(amounts).hasSameSizeAs(gross);
                assertThat(amounts.stream().mapToLong(Long::longValue).sum()).as("split of %d over %s", value,
                        gross).isEqualTo(value);
                assertThat(amounts).allSatisfy(share -> assertThat(share).isGreaterThanOrEqualTo(0));
            }
            assertThat(RefundCalculator.lineAmountCentavos(total, gross).stream()
                    .mapToLong(Long::longValue).sum()).isEqualTo(total);
        }
    }

    @Test
    void aFreeRewardLineAmongTheRefundedLinesTakesAZeroShareAndTheOthersStillSumToTheTotal() {
        List<Long> gross = List.of(20_000L, 0L, 5_000L);

        List<Long> amounts = RefundCalculator.lineAmountCentavos(14_286, gross);

        assertThat(amounts.get(1)).isZero();
        assertThat(amounts.stream().mapToLong(Long::longValue).sum()).isEqualTo(14_286);
    }

    @Test
    void aFullRefundAfterAnAmountRefundSplitsAnAmountSmallerThanItsLineGrosses() {
        // The earlier amount refund reduced the remaining payable without taking any unit off any line, so the
        // lines still carry their full catalog value while the money left to return is smaller.
        List<Long> gross = List.of(45_000L, 15_000L);

        List<Long> amounts = RefundCalculator.lineAmountCentavos(30_500, gross);

        assertThat(amounts.stream().mapToLong(Long::longValue).sum()).isEqualTo(30_500);
        assertThat(amounts.get(0)).isLessThan(gross.get(0));
    }

    @Test
    void linesWorthNothingCarryNoAmountAndAnAmountOnThemIsACalculatorFault() {
        assertThat(RefundCalculator.lineAmountCentavos(0, List.of(0L, 0L))).containsExactly(0L, 0L);
        assertThat(RefundCalculator.lineAmountCentavos(0, List.of())).isEmpty();

        assertThatThrownBy(() -> RefundCalculator.lineAmountCentavos(1, List.of(0L, 0L)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anIndependentPerLineRoundingWouldBeCaughtByTheSameProperty() {
        // Three equal lines and an amount of 100: one cumulative allocation gives 33, 34, 33 which sums to 100.
        // Rounding each line on its own gives 33, 33, 33 - the mistake the formula exists to prevent.
        List<Long> gross = List.of(100L, 100L, 100L);
        long independent = gross.stream()
                .mapToLong(lineGross -> RefundCalculator.allocate(100, lineGross, 300)).sum();

        assertThat(RefundCalculator.lineAmountCentavos(100, gross).stream().mapToLong(Long::longValue).sum())
                .isEqualTo(100);
        assertThat(independent).isNotEqualTo(100);
    }

    @Test
    void aLineTotalThatIsNotAWholeMultipleOfItsQuantityCannotBePriced() {
        assertThat(RefundCalculator.lineGrossCentavos(60_000, 3, 2)).isEqualTo(40_000);
        assertThat(RefundCalculator.lineGrossCentavos(60_000, 3, 0)).isZero();
        assertThat(RefundCalculator.lineGrossCentavos(60_000, 3, 3)).isEqualTo(60_000);

        assertThatThrownBy(() -> RefundCalculator.lineGrossCentavos(100, 3, 1))
                .isInstanceOfSatisfying(ApiProblemException.class, problem ->
                        assertThat(problem.problemCode()).isEqualTo("refund-calculation-unavailable"));
        assertThatThrownBy(() -> RefundCalculator.lineGrossCentavos(100, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefundCalculator.lineGrossCentavos(100, 2, 3))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aStoredLineWhoseTotalCannotBeDividedIntoUnitsRefusesTheWholeRefund() {
        RefundFacts facts = RefundFacts.order().line(3, 100);
        OrderFacts order = facts.build();
        StatutoryCalculation charged = charged(order, null, DiscountSelectionOption.MERCHANT);

        assertThatThrownBy(() -> line(order, charged, charged, null, DiscountSelectionOption.MERCHANT,
                Map.of(0, 2)))
                .isInstanceOfSatisfying(ApiProblemException.class, problem ->
                        assertThat(problem.problemCode()).isEqualTo("refund-calculation-unavailable"));
    }

    // --------------------------------------------------------------------------- the per-line clamp (§6.4)

    @Test
    void theSameThreeAdjustmentsRefundedTwoUnitsDeepKeepTheLineExactlyRatherThanOneCentavoShort() {
        // The mirror of the clamp: with c = 2 the three roundings keep 99 against a scaled line total of 100,
        // which would leave a fully discounted order owing one centavo it was never charged.
        RefundFacts facts = RefundFacts.order().line(3, 300)
                .applicationsOnOneLine(0, PromotionType.PERCENTAGE, 100, 100, 100);
        OrderFacts order = facts.build();
        StatutoryCalculation charged = charged(order, null, DiscountSelectionOption.MERCHANT);
        assertThat(charged.payableCentavos()).isZero();

        RefundComponents refund = line(order, charged, charged, null, DiscountSelectionOption.MERCHANT,
                Map.of(0, 1));

        assertThat(refund.remainder().merchantDiscountCentavos()).isEqualTo(100);
        assertThat(refund.remainder().grossCentavos()).isEqualTo(100);
        assertThat(refund.remainder().payableCentavos()).isZero();
        assertThat(refund.amountCentavos()).isZero();
    }

    @Test
    void threeAdjustmentsOnOneLineAreClampedToTheLinesOwnScaledTotal() {
        // q = 3, c = 1, three applications of 100 centavos on a 300-centavo line: the scaled discounts would be
        // 3 x 67 = 201 against a scaled line total of 200.
        RefundFacts facts = RefundFacts.order().line(3, 300)
                .applicationsOnOneLine(0, PromotionType.PERCENTAGE, 100, 100, 100);
        OrderFacts order = facts.build();
        StatutoryCalculation charged = charged(order, null, DiscountSelectionOption.MERCHANT);
        assertThat(charged.merchantDiscountCentavos()).isEqualTo(300);
        assertThat(charged.payableCentavos()).isZero();

        RefundComponents refund = line(order, charged, charged, null, DiscountSelectionOption.MERCHANT,
                Map.of(0, 2));

        assertThat(refund.remainder().merchantDiscountCentavos()).isEqualTo(200);
        assertThat(refund.remainder().grossCentavos()).isEqualTo(200);
        assertThat(refund.remainder().payableCentavos()).isZero();
        assertThat(refund.merchantDiscountCentavos()).isEqualTo(100);
    }

    @Test
    void theClampedResultIsTheSameWhicheverOrderTheAdjustmentsArrivedIn() {
        RefundFacts ascending = RefundFacts.order().line(3, 300)
                .applicationsOnOneLine(0, PromotionType.PERCENTAGE, 50, 100, 150);
        RefundFacts descending = RefundFacts.order().line(3, 300)
                .applicationsOnOneLine(0, PromotionType.PERCENTAGE, 150, 100, 50);

        // The clamp takes the surplus off the largest scaled adjustment first, with ties broken by application
        // id, which is what makes it deterministic; what a caller can see of it is the line's own total.
        assertThat(remainderOf(ascending).merchantDiscountCentavos()).isEqualTo(200);
        assertThat(remainderOf(descending).merchantDiscountCentavos()).isEqualTo(200);
        assertThat(remainderOf(ascending)).isEqualTo(remainderOf(descending));
    }

    @Test
    void aLinesScaledAdjustmentsNeverKeepMoreThanTheLineDoesForAnyNumberOfThem() {
        for (int adjustmentCount = 1; adjustmentCount <= 6; adjustmentCount++) {
            long[] discounts = new long[adjustmentCount];
            java.util.Arrays.fill(discounts, 600 / adjustmentCount);
            RefundFacts facts = RefundFacts.order().line(6, 600)
                    .applicationsOnOneLine(0, PromotionType.PERCENTAGE, discounts);
            OrderFacts order = facts.build();
            StatutoryCalculation charged = charged(order, null, DiscountSelectionOption.MERCHANT);

            for (int left = 0; left <= 6; left++) {
                StatutoryCalculation remainder = line(order, charged, charged, null,
                        DiscountSelectionOption.MERCHANT, Map.of(0, left)).remainder();
                assertThat(remainder.merchantDiscountCentavos())
                        .as("%d adjustments, %d units left", adjustmentCount, left)
                        .isLessThanOrEqualTo(100L * left);
                assertThat(remainder.grossCentavos()).isEqualTo(100L * left);
            }
        }
    }

    // ------------------------------------------------------------------------------------ the no-claim path

    @Test
    void anOrderWithNoClaimReproducesWhatCheckoutWroteForAPlainAndAPromotedOrder() {
        StatutoryDiscountCalculator checkout = new StatutoryDiscountCalculator();

        RefundFacts plain = RefundFacts.order().line(2, 50_000).line(1, 6_000);
        OrderFacts plainOrder = plain.build();
        StatutoryCalculation plainCheckout = checkout.calculate(new StatutoryCalculationInput(null, List.of(
                new StatutoryCalculationInput.Line(50_000, TaxTreatment.VATABLE, true),
                new StatutoryCalculationInput.Line(6_000, TaxTreatment.VATABLE, true))));
        assertThat(charged(plainOrder, null, DiscountSelectionOption.MERCHANT)).isEqualTo(plainCheckout);

        RefundFacts promoted = RefundFacts.order().line(3, 45_000)
                .application(1, PromotionType.PERCENTAGE, Map.of(0, 4_500L));
        OrderFacts promotedOrder = promoted.build();
        StatutoryCalculation promotedCheckout = checkout.calculate(new StatutoryCalculationInput(null, List.of(
                new StatutoryCalculationInput.Line(40_500, TaxTreatment.VATABLE, true))))
                .withMerchantDiscount(4_500);
        assertThat(charged(promotedOrder, null, DiscountSelectionOption.MERCHANT)).isEqualTo(promotedCheckout);

        // And the refund path prices such an order through the same no-claim candidate.
        RefundComponents refund = line(promotedOrder, promotedCheckout, promotedCheckout, null,
                DiscountSelectionOption.MERCHANT, Map.of(0, 2));
        assertThat(refund.amountCentavos()).isEqualTo(13_500);
        assertThat(refund.vatExemptCentavos()).isZero();
        assertThat(refund.statutoryDiscountCentavos()).isZero();
    }

    @Test
    void aRejectedClaimIsPricedWithNoClaimTypeAtAll() {
        RefundFacts facts = RefundFacts.order().line(2, 40_000);
        OrderFacts order = facts.build();
        // A rejected claim was charged the merchant candidate, which is the no-claim price.
        StatutoryCalculation rejected = charged(order, null, DiscountSelectionOption.MERCHANT);

        RefundComponents refund = line(order, rejected, rejected, null, DiscountSelectionOption.MERCHANT,
                Map.of(0, 1));

        assertThat(refund.amountCentavos()).isEqualTo(20_000);
        assertThat(refund.vatExemptCentavos()).isZero();
        assertThat(refund.statutoryDiscountCentavos()).isZero();
    }

    // -------------------------------------------------------------------------------- the self-check (D45)

    @Test
    void theRemainderOfARefundOfNothingIsTheChargedSnapshotComponentForComponentOnFiveOrderShapes() {
        for (OrderFacts order : fiveOrderShapes()) {
            StatutoryClaimType claim = claimOf(order);
            DiscountSelectionOption option = optionOf(order);
            StatutoryCalculation charged = charged(order, claim, option);

            Map<UUID, Integer> everythingLeft = new LinkedHashMap<>();
            order.keys().quantityByPosition()
                    .forEach((position, quantity) -> everythingLeft.put(RefundFacts.lineId(position), quantity));
            RefundComponents refund = calculator.price(order, charged, charged, claim, option, everythingLeft,
                    null);

            assertThat(refund.amountCentavos()).isZero();
            assertThat(refund.remainder()).isEqualTo(charged);
            assertThat(refund.remainder().eligibleGrossCentavos()).isEqualTo(charged.eligibleGrossCentavos());
            assertThat(refund.remainder().eligibleBaseCentavos()).isEqualTo(charged.eligibleBaseCentavos());
            assertThat(refund.remainder().nonEligibleCentavos()).isEqualTo(charged.nonEligibleCentavos());
        }
    }

    @Test
    void aStoredSnapshotThatNoLongerReproducesTheChargedOrderRefusesRatherThanRefunds() {
        RefundFacts facts = RefundFacts.order().line(2, 40_000);
        OrderFacts order = facts.build();
        StatutoryCalculation charged = charged(order, StatutoryClaimType.SENIOR_CITIZEN,
                DiscountSelectionOption.STATUTORY);
        StatutoryCalculation corrupted = new StatutoryCalculation(charged.grossCentavos() + 100,
                charged.merchantDiscountCentavos(), charged.postPromotionGrossCentavos() + 100,
                charged.eligibleGrossCentavos(), charged.eligibleBaseCentavos(), charged.vatExemptCentavos(),
                charged.discountCentavos(), charged.nonEligibleCentavos() + 100,
                charged.payableCentavos() + 100);

        assertThatThrownBy(() -> line(order, corrupted, corrupted, StatutoryClaimType.SENIOR_CITIZEN,
                DiscountSelectionOption.STATUTORY, Map.of(0, 1)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("charged snapshot reproduction");
    }

    @Test
    void aCorruptedAdjustmentRowMakesTheSelfCheckRaiseRatherThanRefund() {
        RefundFacts facts = RefundFacts.order().line(2, 40_000)
                .application(1, PromotionType.PERCENTAGE, Map.of(0, 4_000L));
        OrderFacts honest = facts.build();
        StatutoryCalculation charged = charged(honest, null, DiscountSelectionOption.MERCHANT);

        // The adjustment row now disagrees with the line's stored merchant discount, which is the shape a
        // corrupted or half-migrated row has.
        List<SelectionInput.SelectionAdjustment> corrupted = List.of(
                new SelectionInput.SelectionAdjustment(RefundFacts.applicationId(1), 0, 1_000));
        OrderFacts broken = new OrderFacts(new SelectionFacts(honest.facts().lines(),
                honest.facts().applications(), corrupted), honest.keys());

        assertThatThrownBy(() -> line(broken, charged, charged, null, DiscountSelectionOption.MERCHANT,
                Map.of(0, 1)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("charged snapshot reproduction");
    }

    @Test
    void aLinePositionWithNoSoldQuantityIsACalculatorFaultRatherThanARefusal() {
        RefundFacts facts = RefundFacts.order().line(1, 10_000);
        OrderFacts order = facts.build();
        StatutoryCalculation charged = charged(order, null, DiscountSelectionOption.MERCHANT);
        OrderFacts broken = new OrderFacts(order.facts(),
                new OrderFacts.PricedLineKeys(Map.of(0, RefundFacts.lineId(0)), Map.of(0, 0)));

        assertThatThrownBy(() -> line(broken, charged, charged, null, DiscountSelectionOption.MERCHANT,
                Map.of(0, 0))).isInstanceOf(IllegalStateException.class);
    }

    // --------------------------------------------------------------------------------------------- helpers

    /** The five order shapes D45's property is asserted over. */
    private List<OrderFacts> fiveOrderShapes() {
        return List.of(
                // 1. plain
                RefundFacts.order().line(2, 50_000).line(1, 6_000).build(),
                // 2. promoted, no claim
                RefundFacts.order().line(3, 45_000)
                        .application(1, PromotionType.PERCENTAGE, Map.of(0, 4_500L)).build(),
                // 3. statutory selected, with a bundle line and a promotion reward line
                RefundFacts.order().line(2, 40_000).bundleLine(1, 9_000).rewardLine(1, 5_000)
                        .application(1, PromotionType.BUNDLE, Map.of(1, 1_000L))
                        .application(2, PromotionType.FREE_ITEM, Map.of(2, 5_000L)).build(),
                // 4. a percentage deal the statutory benefit superseded
                RefundFacts.order().line(1, 100, TaxTreatment.VATABLE, false)
                        .line(1, 200, TaxTreatment.VATABLE, true)
                        .application(1, PromotionType.PERCENTAGE, Map.of(0, 10L, 1, 20L)).build(),
                // 5. a rejected claim, priced as the merchant candidate
                RefundFacts.order().line(2, 30_000).line(1, 4_000).build());
    }

    // ------------------------------------------------------------------------- a non-VAT restaurant (H1)

    @Test
    void aRefundOfANonVatOrderIsPricedUnderTheRegistrationTheSaleWasChargedUnder() {
        // 2 x Chicken adobo at P200.00 in a restaurant whose prices carry no VAT, one unit refunded.
        OrderFacts order = RefundFacts.order().line(2, 40_000).build();
        StatutoryClaimType claim = StatutoryClaimType.SENIOR_CITIZEN;
        StatutoryCalculation charged = selector.candidates(order.facts(), claim,
                selector.classification(order.facts()), TaxProfile.NON_VAT).statutory();
        assertThat(charged.vatExemptCentavos()).isZero();
        assertThat(charged.payableCentavos()).isEqualTo(32_000);

        RefundComponents refund = calculator.price(order, charged, charged, claim,
                DiscountSelectionOption.STATUTORY, Map.of(RefundFacts.lineId(0), 1), null, TaxProfile.NON_VAT);

        assertThat(refund.vatExemptCentavos()).isZero();
        assertThat(refund.statutoryDiscountCentavos()).isEqualTo(4_000);
        assertThat(refund.amountCentavos()).isEqualTo(16_000);
        assertThat(refund.remainder().payableCentavos())
                .isEqualTo(charged.payableCentavos() - refund.amountCentavos());
        // Priced as if the prices carried VAT, the same refund cannot reproduce what the diner was charged, which
        // is exactly the self-check that makes the profile reach this path at all.
        assertThatThrownBy(() -> calculator.price(order, charged, charged, claim,
                DiscountSelectionOption.STATUTORY, Map.of(RefundFacts.lineId(0), 1), null))
                .isInstanceOf(IllegalStateException.class);
    }

    private static StatutoryClaimType claimOf(OrderFacts order) {
        // Shapes 3 and 4 carry a verified claim; the others are priced with no claim at all.
        boolean statutory = order.facts().lines().stream().anyMatch(line -> !line.statutoryDiscountEligible())
                || order.facts().lines().stream().anyMatch(SelectionInput.SelectionLine::bundleLine);
        return statutory ? StatutoryClaimType.SENIOR_CITIZEN : null;
    }

    private static DiscountSelectionOption optionOf(OrderFacts order) {
        return claimOf(order) == null ? DiscountSelectionOption.MERCHANT : DiscountSelectionOption.STATUTORY;
    }

    /** What the order was charged, derived through the same two selector methods a refund uses. */
    private StatutoryCalculation charged(OrderFacts order, StatutoryClaimType claimType,
            DiscountSelectionOption option) {
        BestEligibleDiscountSelector.Candidates candidates = selector.candidates(order.facts(), claimType,
                selector.classification(order.facts()));
        return option == DiscountSelectionOption.STATUTORY ? candidates.statutory() : candidates.merchant();
    }

    private RefundComponents line(OrderFacts order, StatutoryCalculation charged, StatutoryCalculation previous,
            StatutoryClaimType claimType, DiscountSelectionOption option, Map<Integer, Integer> leftByPosition) {
        Map<UUID, Integer> left = new LinkedHashMap<>();
        leftByPosition.forEach((position, quantity) -> left.put(RefundFacts.lineId(position), quantity));
        return calculator.price(order, charged, previous, claimType, option, left, null);
    }

    private RefundComponents amount(OrderFacts order, StatutoryCalculation charged, StatutoryCalculation previous,
            StatutoryClaimType claimType, DiscountSelectionOption option, long amountCentavos) {
        return calculator.price(order, charged, previous, claimType, option, null, amountCentavos);
    }

    private static Map<Integer, Integer> nothingLeft(OrderFacts order) {
        Map<Integer, Integer> left = new LinkedHashMap<>();
        order.keys().quantityByPosition().keySet().forEach(position -> left.put(position, 0));
        return left;
    }

    private StatutoryCalculation remainderOf(RefundFacts facts) {
        OrderFacts order = facts.build();
        StatutoryCalculation charged = charged(order, null, DiscountSelectionOption.MERCHANT);
        return line(order, charged, charged, null, DiscountSelectionOption.MERCHANT, Map.of(0, 2)).remainder();
    }

    private static void assertEveryComponentIsNonNegativeAndWithin(RefundComponents refund,
            StatutoryCalculation previous) {
        assertThat(refund.amountCentavos()).isBetween(0L, previous.payableCentavos());
        assertThat(refund.grossCentavos()).isBetween(0L, previous.grossCentavos());
        assertThat(refund.merchantDiscountCentavos()).isBetween(0L, previous.merchantDiscountCentavos());
        assertThat(refund.vatExemptCentavos()).isBetween(0L, previous.vatExemptCentavos());
        assertThat(refund.statutoryDiscountCentavos()).isBetween(0L, previous.discountCentavos());
        assertThat(refund.remainder().eligibleBaseCentavos()).isGreaterThanOrEqualTo(0);
        assertThat(refund.remainder().vatExemptCentavos())
                .isEqualTo(refund.remainder().eligibleGrossCentavos()
                        - refund.remainder().eligibleBaseCentavos());
    }

}
