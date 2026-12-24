package ph.quickdish.api.payment;

import java.util.Locale;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.ordering.CanonicalUuidDeserializer;
import ph.quickdish.api.payment.SettlementService.OnlineAllocationCommand;
import ph.quickdish.api.payment.SettlementViews.CashAllocationView;
import ph.quickdish.api.payment.SettlementViews.OnlineAllocationStart;
import ph.quickdish.api.payment.SettlementViews.SubjectPath;
import ph.quickdish.api.payment.SettlementViews.SubjectSettlementView;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * Reading a bill and settling it across several tenders. Transport only: the restaurant and the staff member come
 * from the verified access token, never from the body, which can carry no price and no change amount.
 *
 * <p>An allocation that took money or opened a session answers {@code 201}; a repeat of the same
 * {@code clientRequestId} answers {@code 200} with what it already produced. There is no {@code Location} header,
 * because a payment has no URL of its own, and no receipt is issued here: the console reads the subject's receipt
 * route once the bill is settled in full.
 */
@RestController
class StaffSettlementController {

    private final SettlementService settlements;

    StaffSettlementController(SettlementService settlements) {
        this.settlements = settlements;
    }

    @GetMapping(path = "/api/staff/v1/settlements/{subjectKind}/{subjectId}",
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<SubjectSettlementView> read(@PathVariable String subjectKind, @PathVariable UUID subjectId) {
        return noStore(settlements.read(path(subjectKind), subjectId), HttpStatus.OK);
    }

    @PostMapping(path = "/api/staff/v1/settlements/{subjectKind}/{subjectId}/cash-allocations",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<CashAllocationView> addCash(@PathVariable String subjectKind, @PathVariable UUID subjectId,
            @RequestBody CashAllocationBody body) {
        SettlementService.Collected collected = settlements.addCash(path(subjectKind), subjectId,
                body.toCommand());
        return noStore(collected.view(), collected.replayed() ? HttpStatus.OK : HttpStatus.CREATED);
    }

    @PostMapping(path = "/api/staff/v1/settlements/{subjectKind}/{subjectId}/online-allocations",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<OnlineAllocationStart> startOnline(@PathVariable String subjectKind,
            @PathVariable UUID subjectId, @RequestBody OnlineAllocationBody body) {
        SettlementService.Started started = settlements.startOnline(path(subjectKind), subjectId,
                body.toCommand());
        return noStore(started.view(), started.replayed() ? HttpStatus.OK : HttpStatus.CREATED);
    }

    /**
     * The path segment naming which kind of bill this is. An unknown segment is a {@code 404} rather than a
     * {@code 400}: a URL that names no bill of this product looks exactly like one naming a bill that is not this
     * restaurant's.
     */
    private static SubjectPath path(String subjectKind) {
        try {
            return SubjectPath.valueOf(subjectKind.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            throw new ApiProblemException(HttpStatus.NOT_FOUND, "The requested resource was not found.");
        }
    }

    private static <T> ResponseEntity<T> noStore(T body, HttpStatus status) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }

    /**
     * The wire body of a cash allocation: a request key, how much of the bill it settles, what the customer handed
     * over, and the balance the screen showed.
     *
     * @param amountCentavos absent or null means the whole remaining balance, so an undivided sale behaves exactly
     *        as it does today
     */
    record CashAllocationBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            Long amountCentavos, long tenderedCentavos, long expectedRemainingCentavos,
            @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID registerId) {

        CashTenderCommand toCommand() {
            return new CashTenderCommand(clientRequestId, tenderedCentavos, expectedRemainingCentavos,
                    amountCentavos, registerId);
        }
    }

    /** The wire body of an online allocation. It names no provider field of any kind. */
    record OnlineAllocationBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            Long amountCentavos, long expectedRemainingCentavos) {

        OnlineAllocationCommand toCommand() {
            return new OnlineAllocationCommand(clientRequestId, amountCentavos, expectedRemainingCentavos);
        }
    }
}
