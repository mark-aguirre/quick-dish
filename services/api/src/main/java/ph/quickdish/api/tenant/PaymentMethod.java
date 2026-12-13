package ph.quickdish.api.tenant;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Arrays;

/** Payment methods a restaurant can offer through PayMongo Hosted Checkout. */
public enum PaymentMethod {
    CARD("card"),
    GCASH("gcash"),
    PAYMAYA("paymaya"),
    QRPH("qrph");

    private final String wireName;

    PaymentMethod(String wireName) {
        this.wireName = wireName;
    }

    /** The lowercase name used in the API and the database. */
    public String wireName() {
        return wireName;
    }

    /**
     * Validates wire names and returns them de-duplicated in the canonical order
     * (card, gcash, paymaya, qrph).
     *
     * @throws IllegalArgumentException when empty, null, or containing an unknown method
     */
    public static List<String> canonicalize(Collection<String> wireNames) {
        if (wireNames == null || wireNames.isEmpty()) {
            throw new IllegalArgumentException("At least one payment method must be enabled");
        }
        for (String name : wireNames) {
            if (Arrays.stream(values()).noneMatch(method -> method.wireName.equals(Objects.toString(name, null)))) {
                throw new IllegalArgumentException("Payment methods must be among card, gcash, paymaya, qrph");
            }
        }
        return Arrays.stream(values()).map(PaymentMethod::wireName).filter(wireNames::contains).toList();
    }

    /**
     * What checkout offers: the restaurant's own choice narrowed to what its PayMongo setup supports. A restaurant
     * that chose nothing follows the setup, and so does one whose choice has no method left in common with it,
     * because an empty set would make the provider reject the session outright.
     *
     * @param supported the methods the stored credentials enable, in canonical order
     * @param selected the restaurant's choice, or null to follow the setup
     */
    public static List<String> effective(List<String> supported, List<String> selected) {
        List<String> ceiling = supported == null ? List.of() : supported;
        if (selected == null || selected.isEmpty()) {
            return ceiling;
        }
        List<String> narrowed = ceiling.stream().filter(selected::contains).toList();
        return narrowed.isEmpty() ? ceiling : narrowed;
    }
}