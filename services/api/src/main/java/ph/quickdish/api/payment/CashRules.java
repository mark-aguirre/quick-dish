package ph.quickdish.api.payment;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The refusals of a cash tender, each with the stable problem code a client branches on. No message names the
 * drawer's contents, a provider identifier or anything of another restaurant.
 */
final class CashRules {

    private CashRules() {
    }

    /** The tender itself is the problem: below the amount due, or more than the change cap above it. */
    static ApiProblemException tenderInvalid(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, message, "cash-tender-invalid");
    }

    /**
     * The subject cannot take cash at all: an order that is not awaiting payment, a share that is paid or void, or
     * a subject whose amount due is zero, which is released with no payment at all.
     */
    static ApiProblemException notCollectable(String message) {
        return new ApiProblemException(HttpStatus.CONFLICT, message, "cash-not-collectable");
    }

    /** The amount due moved between the screen being drawn and the cashier confirming the tender. */
    static ApiProblemException amountChanged(long currentAmountCentavos) {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "The amount due is now PHP %s. Read it again and take the tender against that."
                        .formatted(Money.pesos(currentAmountCentavos)),
                "cash-amount-changed");
    }

    /** A live hosted checkout could not be confirmed closed at the provider, so nothing was collected. */
    static ApiProblemException paymentInProgress() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "Someone may still be paying for this online. Try again in a moment.", "payment-in-progress");
    }

    /**
     * The tender is more than the bill still owes. It is refused here and unrepresentable in the database, so a
     * bill can never be settled twice however the request arrived.
     */
    static ApiProblemException overpaymentRefused(long remainingCentavos) {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This bill only has PHP %s left to pay. Take that, or less."
                        .formatted(Money.pesos(remainingCentavos)),
                "overpayment-refused");
    }

    /** The subject already has a paid payment, which two cashiers racing for one order is one way to reach. */
    static ApiProblemException alreadySettled() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This has already been paid. Read it again before taking any money.", "payment-already-settled");
    }

    /** The request key already took a tender for another subject, so it cannot answer for this one. */
    static ApiProblemException requestKeyReused() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This request key was already used for a different tender.", "request-key-reused");
    }

    /** An order or share this restaurant does not have, and an unknown id, look exactly alike. */
    static ApiProblemException notFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, "The requested resource was not found.");
    }
}
