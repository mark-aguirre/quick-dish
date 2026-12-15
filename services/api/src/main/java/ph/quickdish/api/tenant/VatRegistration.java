package ph.quickdish.api.tenant;

/**
 * Whether a restaurant is VAT-registered. {@code VAT_REGISTERED} means its menu prices are VAT-inclusive at the
 * national rate, so a statutory claim removes that VAT before it discounts; {@code NON_VAT} means the prices carry
 * no VAT at all, so there is nothing to remove and a receipt reports the whole sale as non-VAT sales.
 *
 * <p>Every restaurant that existed before tax settings reads {@code VAT_REGISTERED}, which is how it was already
 * priced, and so does every calculation snapshot written before the registration was frozen on it.
 */
public enum VatRegistration {
    VAT_REGISTERED,
    NON_VAT;

    /** The registration a stored value names, where an absent one means the restaurant was VAT-registered. */
    public static VatRegistration orDefault(String stored) {
        return stored == null || stored.isBlank() ? VAT_REGISTERED : valueOf(stored);
    }

    public boolean vatRegistered() {
        return this == VAT_REGISTERED;
    }
}
