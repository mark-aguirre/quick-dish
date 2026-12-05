package ph.quickdish.api.discount;

import java.math.BigDecimal;

/** Versioned constants for the first Philippine Senior Citizen and PWD calculation policy. */
public final class StatutoryPolicy {

    public static final String VERSION = "PH_STATUTORY_DISCOUNT_1.0";
    /** The selection rule that chose between the merchant and statutory options, versioned on its own. */
    public static final String SELECTION_VERSION = "QUICKDISH_DISCOUNT_SELECTION_1.0";
    public static final BigDecimal VAT_MULTIPLIER = new BigDecimal("1.12");
    public static final BigDecimal DISCOUNT_RATE = new BigDecimal("0.20");

    private StatutoryPolicy() {
    }
}
