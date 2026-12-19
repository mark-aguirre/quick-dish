package ph.quickdish.api.ordering;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.ordering.StaffOrderViews.OrderDetail;
import ph.quickdish.api.ordering.StaffOrderViews.OrderPage;

/**
 * Staff order list and detail for {@code ADMIN} and {@code KITCHEN} staff. Transport only: the restaurant comes from
 * the access token through {@link StaffOrderService}, never from a parameter. Filters are {@code query},
 * {@code status}, and {@code from}/{@code to} (ISO dates). Responses are never cached.
 */
@RestController
@RequestMapping("/api/staff/v1/orders")
@PreAuthorize("hasAuthority('PERM_ORDER_READ')")
class StaffOrderController {

    private final StaffOrderService orders;

    StaffOrderController(StaffOrderService orders) {
        this.orders = orders;
    }

    @GetMapping
    ResponseEntity<OrderPage> list(
            @RequestParam(required = false) @Size(max = 100) String query,
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "" + StaffOrderService.DEFAULT_PAGE_SIZE) @Min(1)
            @Max(StaffOrderService.MAX_PAGE_SIZE) int size) {
        return noStore(orders.list(query, status, from, to, page, size));
    }

    @GetMapping("/{orderId}")
    ResponseEntity<OrderDetail> get(@PathVariable UUID orderId) {
        return noStore(orders.get(orderId));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
