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
}