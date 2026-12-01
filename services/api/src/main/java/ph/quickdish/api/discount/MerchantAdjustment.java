package ph.quickdish.api.discount;

import java.util.List;
import java.util.Objects;

/**
 * The merchant promotion amounts an order already carries, handed to the statutory layer. Merchant promotions run
 * first and the statutory Senior Citizen/PWD rules then work from the resulting net line amounts, so this is the
 * only way a merchant discount reaches a calculation snapshot.
 *
 * @param policyVersion the promotion policy that produced the discount; required once there is one
 * @param merchantDiscountCentavos what the merchant promotions took off the whole order
 * @param lineDiscountCentavos what they took off each line, in line position order, or empty when the supplied
 *        line amounts are already net
 */
public record MerchantAdjustment(String policyVersion, long merchantDiscountCentavos,
        List<Long> lineDiscountCentavos) {

    private static final MerchantAdjustment NONE = new MerchantAdjustment(null, 0, List.of());

    public MerchantAdjustment {
        lineDiscountCentavos = List.copyOf(lineDiscountCentavos);
        if (merchantDiscountCentavos < 0) {
            throw new IllegalArgumentException("A merchant discount must not be negative");
        }
        if (merchantDiscountCentavos > 0 && policyVersion == null) {
            throw new IllegalArgumentException("A merchant discount must name the policy that produced it");
        }
        if (!lineDiscountCentavos.isEmpty()) {
            long allocated = 0;
            for (Long line : lineDiscountCentavos) {
                if (line == null || line < 0) {
                    throw new IllegalArgumentException("A merchant line discount must not be negative");
                }
                allocated = Math.addExact(allocated, line);
            }
            if (allocated != merchantDiscountCentavos) {
                throw new IllegalArgumentException("Merchant line discounts do not add up to the merchant discount");
            }
        }
    }

    /** An order no merchant promotion touched. */
    public static MerchantAdjustment none() {
        return NONE;
    }

    /** The discounts to subtract from gross line amounts, which also decide the order's merchant discount. */
    public static MerchantAdjustment fromGrossLines(String policyVersion, List<Long> lineDiscountCentavos) {
        Objects.requireNonNull(lineDiscountCentavos, "lineDiscountCentavos");
        long total = 0;
        for (Long line : lineDiscountCentavos) {
            total = Math.addExact(total, line == null ? 0 : line);
        }
        return new MerchantAdjustment(policyVersion, total, lineDiscountCentavos);
    }

    /** The discount of an order whose stored line amounts are already net, such as a stored claim decision. */
    public static MerchantAdjustment alreadyDeducted(String policyVersion, long merchantDiscountCentavos) {
        return new MerchantAdjustment(policyVersion, merchantDiscountCentavos, List.of());
    }

    /** What to subtract from the gross amount of one line; zero when the supplied amounts are already net. */
    public long lineDiscountCentavos(int position) {
        return position < lineDiscountCentavos.size() ? lineDiscountCentavos.get(position) : 0;
    }
}
