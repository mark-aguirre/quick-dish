package ph.quickdish.api.catalog;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/**
 * Request bodies of the staff catalog API. Money is whole PHP centavos in a JSON integer; there is no currency and
 * no restaurant field, because the restaurant comes only from the access token. Unknown properties are rejected
 * by the Jackson configuration. Required fields are boxed so an absent value is a validation error, not a default.
 */
public final class CatalogRequests {
    private CatalogRequests() {
    }

    /**
     * Create or replace a category. This is a whole-document replace, not a patch: {@code stationId} follows the
     * same rule as every other field, so an absent or null value clears the kitchen station assignment, and a
     * write that means to keep the station must send it.
     */
    public record CategoryRequest(
            @NotBlank @Size(max = CatalogRules.CATEGORY_NAME_MAX) String name,
            @NotNull @Min(0) @Max(CatalogRules.POSITION_MAX) Integer position,
            @NotNull Boolean available,
            UUID stationId) {
    }

    /**
     * Create or replace a product, including its modifier groups. A group or option with an {@code id} updates the
     * existing one of this product; one without creates a new one; existing ones that are not listed are removed.
     * {@code imageId} null means no image. {@code stockQuantity} null switches stock tracking off for the product,
     * which is how every product behaved before stock existed.
     *
     * <p>{@code stationOverride} absent means false, which routes the product with its category. {@code stationId}
     * may only be sent while the override is on, and null with the override on is the general kitchen ticket,
     * which is how a drink is kept off the bar's own board.
     */
    public record ProductRequest(
            @NotNull UUID categoryId,
            @NotBlank @Size(max = CatalogRules.PRODUCT_NAME_MAX) String name,
            @Size(max = CatalogRules.DESCRIPTION_MAX) String description,
            @NotNull @Min(0) @Max(CatalogRules.MAX_CENTAVOS) Long priceCentavos,
            @NotNull TaxTreatment taxTreatment,
            @NotNull Boolean statutoryDiscountEligible,
            @NotNull @Min(0) @Max(CatalogRules.POSITION_MAX) Integer position,
            @NotNull Boolean available,
            @NotNull Boolean chefRecommended,
            @Min(0) @Max(CatalogRules.MAX_STOCK) Integer stockQuantity,
            @Min(0) @Max(CatalogRules.MAX_STOCK) Integer lowStockThreshold,
            UUID imageId,
            Boolean stationOverride,
            UUID stationId,
            @NotNull @Size(max = CatalogRules.MAX_GROUPS_PER_PRODUCT)
            List<@NotNull @Valid ModifierGroupRequest> modifierGroups) {
    }

    /** A group of choices. {@code minSelections} 0 is optional; {@code maxSelections} 1 is single choice. */
    public record ModifierGroupRequest(
            UUID id,
            @NotBlank @Size(max = CatalogRules.MODIFIER_NAME_MAX) String name,
            @NotNull @Min(0) @Max(CatalogRules.MAX_OPTIONS_PER_GROUP) Integer minSelections,
            @NotNull @Min(1) @Max(CatalogRules.MAX_OPTIONS_PER_GROUP) Integer maxSelections,
            @NotNull @Min(0) @Max(CatalogRules.POSITION_MAX) Integer position,
            @NotNull @Size(min = 1, max = CatalogRules.MAX_OPTIONS_PER_GROUP)
            List<@NotNull @Valid ModifierOptionRequest> options) {
    }

    /** One choice of a group; {@code priceDeltaCentavos} is added to the product price when it is selected. */
    public record ModifierOptionRequest(
            UUID id,
            @NotBlank @Size(max = CatalogRules.MODIFIER_NAME_MAX) String name,
            @NotNull @Min(0) @Max(CatalogRules.MAX_CENTAVOS) Long priceDeltaCentavos,
            @NotNull @Min(0) @Max(CatalogRules.POSITION_MAX) Integer position,
            @NotNull Boolean available) {
    }

    /** Switch a product on or off the menu. */
    public record AvailabilityRequest(@NotNull Boolean available) {
    }

    /** Add units to a product that already tracks stock. */
    public record RestockRequest(
            @NotNull @Min(1) @Max(CatalogRules.MAX_STOCK) Integer addQuantity) {
    }
}