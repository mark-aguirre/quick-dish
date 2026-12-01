package ph.quickdish.api.ordering;

import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.discount.StatutoryClaimType;

/**
 * A request to create a server-priced order, optionally with one statutory claim and one entered promo code.
 *
 * @param promoCode the single code the diner entered, already trimmed and upper-cased, or null
 */
public record StartCheckoutCommand(TableResolution table, UUID clientRequestId, CheckoutItems items,
        StatutoryClaim statutoryClaim, String promoCode) {

    public StartCheckoutCommand {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(items, "items");
    }

    /** Existing regular-checkout call sites have no statutory claim and no code. */
    public StartCheckoutCommand(TableResolution table, UUID clientRequestId, CheckoutItems items) {
        this(table, clientRequestId, items, null, null);
    }

    /** Existing claim call sites have no code. */
    public StartCheckoutCommand(TableResolution table, UUID clientRequestId, CheckoutItems items,
            StatutoryClaim statutoryClaim) {
        this(table, clientRequestId, items, statutoryClaim, null);
    }

    public record StatutoryClaim(StatutoryClaimType type, String customerName, String idType, String idReference) {
        public StatutoryClaim {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(customerName, "customerName");
            Objects.requireNonNull(idType, "idType");
            Objects.requireNonNull(idReference, "idReference");
        }
    }
}
