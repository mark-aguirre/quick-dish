package ph.quickdish.api.discount;

import java.util.Objects;
import ph.quickdish.api.tenant.VatRegistration;

/**
 * The tax standing one calculation is performed under. The VAT rate itself stays a policy constant, because it is
 * national law rather than a restaurant setting; what is per-restaurant is whether it applies at all.
 *
 * <p>It travels with the input of every calculation rather than being read inside one, so the calculator, the
 * selector and the refund calculator stay pure functions of their arguments.
 */
public record TaxProfile(VatRegistration registration) {

    /** The profile of every restaurant that entered no tax settings, and of every historical snapshot. */
    public static final TaxProfile VAT_REGISTERED = new TaxProfile(VatRegistration.VAT_REGISTERED);
    /** A restaurant whose prices carry no VAT, so there is none to remove from a statutory claim. */
    public static final TaxProfile NON_VAT = new TaxProfile(VatRegistration.NON_VAT);

    public TaxProfile {
        Objects.requireNonNull(registration, "registration");
    }

    /** The profile of one registration, treating an absent one as VAT-registered. */
    public static TaxProfile of(VatRegistration registration) {
        return registration == null || registration == VatRegistration.VAT_REGISTERED ? VAT_REGISTERED : NON_VAT;
    }

    /** Whether the prices this calculation works from carry VAT that a statutory claim has to remove. */
    public boolean vatRegistered() {
        return registration.vatRegistered();
    }
}
