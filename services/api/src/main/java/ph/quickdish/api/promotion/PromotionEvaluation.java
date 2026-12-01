package ph.quickdish.api.promotion;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;

/** Immutable result of evaluating merchant promotions against one trusted priced order. */
public record PromotionEvaluation(
        long grossCentavos,
        long merchantDiscountCentavos,
        long postPromotionSubtotalCentavos,
        List<AppliedPromotion> appliedPromotions,
        List<ComponentAdjustment> componentAdjustments,
        CodeOutcome codeOutcome,
        List<RewardLine> rewardLines) {

    public PromotionEvaluation {
        appliedPromotions = List.copyOf(appliedPromotions);
        componentAdjustments = List.copyOf(componentAdjustments);
        rewardLines = List.copyOf(rewardLines);
        Objects.requireNonNull(codeOutcome, "codeOutcome");
        if (grossCentavos < 0 || merchantDiscountCentavos < 0 || postPromotionSubtotalCentavos < 0
                || grossCentavos - merchantDiscountCentavos != postPromotionSubtotalCentavos) {
            throw new IllegalArgumentException("Promotion evaluation amounts must reconcile");
        }
    }

    public record AppliedPromotion(
            UUID promotionId,
            int revisionNumber,
            String name,
            PromotionType type,
            ActivationMode activationMode,
            long discountCentavos) {

        public AppliedPromotion {
            Objects.requireNonNull(promotionId, "promotionId");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(activationMode, "activationMode");
            if (revisionNumber < 1 || discountCentavos <= 0) {
                throw new IllegalArgumentException("Applied promotion values must be positive");
            }
        }
    }

    public record ComponentAdjustment(
            UUID promotionId,
            int linePosition,
            ComponentType componentType,
            UUID componentId,
            long discountCentavos) {

        public ComponentAdjustment {
            Objects.requireNonNull(promotionId, "promotionId");
            Objects.requireNonNull(componentType, "componentType");
            Objects.requireNonNull(componentId, "componentId");
            if (linePosition < 0 || discountCentavos <= 0) {
                throw new IllegalArgumentException("Component adjustment values must be positive");
            }
        }
    }

    /**
     * One line an item reward added to the order. It is priced at catalog gross like any other line, and the
     * campaign's own adjustment of {@code discountCentavos} is what makes it free or cheaper, so the order still
     * reconciles from its gross.
     *
     * @param linePosition where the line sits in the order, after every line the diner chose; the component
     *        adjustments of this reward address it by the same position
     * @param promotionName the campaign name as published, which is the label the line carries
     * @param quantity how many units were added; never more than {@link PromotionDefinition#MAX_LINE_QUANTITY}
     * @param unitPriceCentavos the product's trusted catalog price
     * @param discountCentavos what the campaign gives away across the whole line
     */
    public record RewardLine(
            int linePosition,
            UUID sourcePromotionId,
            String promotionName,
            UUID productId,
            int quantity,
            long unitPriceCentavos,
            long discountCentavos) {

        public RewardLine {
            Objects.requireNonNull(sourcePromotionId, "sourcePromotionId");
            Objects.requireNonNull(promotionName, "promotionName");
            Objects.requireNonNull(productId, "productId");
            if (linePosition < 0 || quantity < 1 || unitPriceCentavos < 0 || discountCentavos < 0
                    || discountCentavos > Math.multiplyExact(unitPriceCentavos, (long) quantity)) {
                throw new IllegalArgumentException("Reward line quantity, price, and discount are invalid");
            }
        }

        /** The catalog amount of the whole reward line. */
        public long grossCentavos() {
            return Math.multiplyExact(unitPriceCentavos, (long) quantity);
        }
    }

    public enum ComponentType {
        BASE,
        MODIFIER
    }

    public enum CodeOutcome {
        NOT_ENTERED,
        APPLIED,
        UNAVAILABLE,
        BETTER_AUTOMATIC_DEAL
    }
}
