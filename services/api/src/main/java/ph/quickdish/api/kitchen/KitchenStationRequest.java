package ph.quickdish.api.kitchen;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Create or replace a station. There is no restaurant field, because the restaurant comes only from the access
 * token, and unknown properties are rejected by the Jackson configuration. Required fields are boxed so an absent
 * value is a validation error, not a default.
 *
 * @param name what the kitchen calls this place; trimmed, and unique per restaurant ignoring case
 * @param displayPosition where it sits in the restaurant's own order of stations
 * @param destination where this station's work is acknowledged. Optional, and this is a whole-document replace:
 *        absent means {@link StationDestination#KITCHEN_BOARD}, so a write that means to keep another destination
 *        must send it. A change applies to orders placed after it, never to one already on a board
 */
record KitchenStationRequest(
        @NotBlank @Size(max = KitchenStationRules.NAME_MAX) String name,
        @NotNull @Min(0) @Max(KitchenStationRules.POSITION_MAX) Integer displayPosition,
        StationDestination destination) {
}
