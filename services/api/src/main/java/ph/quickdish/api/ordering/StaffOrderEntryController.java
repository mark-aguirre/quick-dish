package ph.quickdish.api.ordering;

import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.ordering.StaffOrderEntryViews.StaffOrderCorrection;
import ph.quickdish.api.ordering.StaffOrderEntryViews.StaffOrderCreated;

/**
 * Entering an order at the counter: {@code POST /api/staff/v1/orders}. Transport only — the restaurant comes from
 * the access token and the staff member from it as well, never from the body, which can carry no restaurant, no
 * author and no price.
 *
 * <p>A new order answers {@code 201}; a repeat of the same {@code clientRequestId} and content answers {@code 200}
 * with the order it already created. There is no {@code Location} header: the order detail is read with the staff
 * order route using the {@code orderId} in the body. The answer carries no order access token, so it is never
 * cached.
 */
@RestController
@RequestMapping("/api/staff/v1/orders")
class StaffOrderEntryController {

    private final StaffOrderEntryService orders;
    private final StaffOrderCorrectionService corrections;

    StaffOrderEntryController(StaffOrderEntryService orders, StaffOrderCorrectionService corrections) {
        this.orders = orders;
        this.corrections = corrections;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<StaffOrderCreated> create(@RequestBody StaffOrderEntryRequest request) {
        StaffOrderCreated created = orders.create(request);
        return ResponseEntity.status(created.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(created);
    }

    /**
     * Correcting an unpaid counter sale: the original is cancelled and a successor is created, in one
     * transaction. A repeat of the same {@code clientRequestId} answers {@code 200} with the correction it
     * already made.
     */
    @PostMapping(path = "/{orderId}/correction", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<StaffOrderCorrection> correct(@PathVariable UUID orderId,
            @RequestBody CorrectStaffOrderRequest request) {
        StaffOrderCorrection corrected = corrections.correct(orderId, request);
        return ResponseEntity.status(corrected.order().replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(corrected);
    }
}
