package ph.quickdish.api.receipt;

import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.receipt.ReceiptViews.PrintView;
import ph.quickdish.api.receipt.ReceiptViews.StaffReceiptView;

/**
 * The restaurant's own copy of a receipt and its print trail, for {@code ADMIN} staff only: it carries the claim
 * holder's name, which is the same class of data as the restaurant's tax identity, and the console reaches it from
 * an administrator-only screen. A kitchen token gets {@code 403}.
 *
 * <p>Transport only: the restaurant comes from the access token, never from a parameter. Responses are never
 * cached, and the print body is deliberately empty — who printed and when are taken from the session and the
 * clock.
 */
@RestController
@RequestMapping("/api/staff/v1/orders")
class StaffReceiptController {

    private final ReceiptService receipts;

    StaffReceiptController(ReceiptService receipts) {
        this.receipts = receipts;
    }

    @PreAuthorize("hasAuthority('PERM_RECEIPT_READ')")
    @GetMapping("/{orderId}/receipt")
    ResponseEntity<StaffReceiptView> receipt(@PathVariable UUID orderId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(receipts.forStaff(orderId));
    }

    @PreAuthorize("hasAuthority('PERM_RECEIPT_REPRINT')")
    @PostMapping("/{orderId}/receipt/prints")
    ResponseEntity<PrintView> recordPrint(@PathVariable UUID orderId) {
        // No Location header: a print has no URL of its own, and the receipt's own GET lists them.
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(receipts.recordPrint(orderId));
    }
}
