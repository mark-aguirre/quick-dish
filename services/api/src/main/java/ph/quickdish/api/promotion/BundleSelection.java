package ph.quickdish.api.promotion;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One bundle a diner put in their order: the published campaign revision it is, and what they chose in each of
 * its groups.
 *
 * <p>It names no price, no discount and no total. The server reads the published revision, checks that every group
 * is filled with products the group allows, prices the chosen items from the catalog, and takes the difference
 * between their normal base total and the bundle price off those lines. The chosen items become ordinary order
 * lines tagged with one generated bundle instance id, so two of the same bundle in one order stay apart, and they
 * are never also sent as ordinary items.
 *
 * @param promotionId the campaign the diner is buying
 * @param revisionNumber the published revision the diner was shown; a newer one makes the selection stale
 * @param groups one entry per group of that revision, naming the group by its position
 */
public record BundleSelection(UUID promotionId, int revisionNumber, List<GroupSelection> groups) {

    /** How many bundles one order may carry. */
    public static final int MAX_BUNDLES = 10;

    public BundleSelection {
        Objects.requireNonNull(promotionId, "promotionId");
        groups = List.copyOf(Objects.requireNonNull(groups, "groups"));
        if (revisionNumber < 1) {
            throw new IllegalArgumentException("A bundle selection must name a published revision");
        }
        if (groups.isEmpty() || groups.size() > PromotionDefinition.MAX_BUNDLE_GROUPS) {
            throw new IllegalArgumentException("A bundle selection needs 1 to %d groups"
                    .formatted(PromotionDefinition.MAX_BUNDLE_GROUPS));
        }
    }

    /** What the diner chose in one group of the bundle. */
    public record GroupSelection(int groupPosition, List<ItemSelection> items) {

        public GroupSelection {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            if (groupPosition < 0) {
                throw new IllegalArgumentException("A bundle group position must not be negative");
            }
            if (items.isEmpty() || items.size() > PromotionDefinition.MAX_LINE_QUANTITY) {
                throw new IllegalArgumentException("A bundle group selection needs at least one item");
            }
        }

        /** How many units the diner chose in this group, which must be exactly what the group requires. */
        public int totalQuantity() {
            int total = 0;
            for (ItemSelection item : items) {
                total = Math.addExact(total, item.quantity());
            }
            return total;
        }
    }

    /**
     * One item chosen inside a group, shaped exactly like an ordinary checkout item so the same catalog rules
     * price it. A required choice such as a size is made here by the diner, which is why a bundle may include a
     * product that cannot be given away as a free reward.
     */
    public record ItemSelection(UUID productId, int quantity, String note, List<UUID> modifierOptionIds) {

        public ItemSelection {
            Objects.requireNonNull(productId, "productId");
            modifierOptionIds = modifierOptionIds == null ? List.of() : List.copyOf(modifierOptionIds);
        }
    }
}
