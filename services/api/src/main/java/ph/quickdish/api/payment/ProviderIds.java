package ph.quickdish.api.payment;

/** Masks a provider's identifier for staff screens: its prefix and last four characters, nothing in between. */
final class ProviderIds {

    private static final String MASK = "****";
    private static final int VISIBLE_TAIL = 4;

    private ProviderIds() {
    }

    /**
     * {@code cs_AbCdEfGh12345678} becomes {@code cs_****5678}. An identifier too short to hide anything, or with no
     * recognizable prefix, is shown as just the mask; null stays null.
     */
    static String mask(String providerId) {
        if (providerId == null) {
            return null;
        }
        int underscore = providerId.indexOf('_');
        int minimum = underscore + 1 + 2 * VISIBLE_TAIL;
        if (underscore < 1 || underscore > 5 || providerId.length() < minimum) {
            return MASK;
        }
        return providerId.substring(0, underscore + 1) + MASK
                + providerId.substring(providerId.length() - VISIBLE_TAIL);
    }
}
