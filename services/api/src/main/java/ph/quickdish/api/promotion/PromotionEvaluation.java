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

    /** Reserved for item rewards introduced by later promotion tasks. */
    public record RewardLine(UUID sourcePromotionId, UUID productId, int quantity, long unitPriceCentavos) {

        public RewardLine {
            Objects.requireNonNull(sourcePromotionId, "sourcePromotionId");
            Objects.requireNonNull(productId, "productId");
            if (quantity < 1 || unitPriceCentavos < 0) {
                throw new IllegalArgumentException("Reward line quantity and price are invalid");
            }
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
