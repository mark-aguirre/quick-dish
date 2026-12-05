package ph.quickdish.api.discount;

/**
 * A customer preference the selection rules forbid: {@code MERCHANT} when the merchant option pays more. This is a
 * lawful refusal of a client's request, not a defect - the client resubmits with {@code BEST} or {@code STATUTORY},
 * and the caller translates it to a {@code 422}. Declared in release 1 and thrown only from release 2, since
 * release 1 always passes {@code BEST} and never reaches that rule.
 */
public final class UnlawfulDiscountPreferenceException extends RuntimeException {

    private final long merchantPayableCentavos;
    private final long statutoryPayableCentavos;

    public UnlawfulDiscountPreferenceException(long merchantPayableCentavos, long statutoryPayableCentavos) {
        super("The merchant promotion costs more than the statutory benefit, so it cannot be selected");
        this.merchantPayableCentavos = merchantPayableCentavos;
        this.statutoryPayableCentavos = statutoryPayableCentavos;
    }

    /** What the refused merchant option would have cost the diner. */
    public long merchantPayableCentavos() {
        return merchantPayableCentavos;
    }

    /** What the statutory option costs them instead. */
    public long statutoryPayableCentavos() {
        return statutoryPayableCentavos;
    }
}
