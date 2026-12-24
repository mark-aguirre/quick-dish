package ph.quickdish.api.shift;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.ordering.CanonicalUuidDeserializer;
import ph.quickdish.api.shift.ShiftRequests.ApproveVarianceCommand;
import ph.quickdish.api.shift.ShiftRequests.CashMovementCommand;
import ph.quickdish.api.shift.ShiftRequests.CloseShiftCommand;
import ph.quickdish.api.shift.ShiftRequests.OpenShiftCommand;
import ph.quickdish.api.shift.ShiftViews.CashMovementView;
import ph.quickdish.api.shift.ShiftViews.CurrentShiftView;
import ph.quickdish.api.shift.ShiftViews.RegisterReadView;
import ph.quickdish.api.shift.ShiftViews.ShiftCloseView;
import ph.quickdish.api.shift.ShiftViews.ShiftPageView;
import ph.quickdish.api.shift.ShiftViews.ShiftView;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * The drawer, for the counter and the floor. Transport only: the restaurant and the staff member come from the
 * verified access token, never from the body, which can carry no expected total and no variance.
 *
 * <p>Nothing here is cached: every response can name a staff member and state what the drawer holds.
 */
@RestController
class StaffShiftController {

    private final ShiftService shifts;

    StaffShiftController(ShiftService shifts) {
        this.shifts = shifts;
    }

    @PostMapping(path = "/api/staff/v1/shifts", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ShiftView> openShift(@RequestBody OpenShiftBody body) {
        ShiftService.Opened opened = shifts.openShift(body.toCommand());
        return ResponseEntity.status(opened.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(opened.shift());
    }

    /** The open shift of one drawer. A request that names no register means the restaurant's oldest open one. */
    @GetMapping("/api/staff/v1/shifts/current")
    ResponseEntity<CurrentShiftView> currentShift(@RequestParam(required = false) UUID registerId) {
        return shifts.currentShift(registerId)
                .map(current -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(current))
                .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }

    @GetMapping("/api/staff/v1/shifts")
    ResponseEntity<ShiftPageView> listShifts(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(shifts.listShifts(from, to, page, size));
    }

    @GetMapping("/api/staff/v1/shifts/{shiftId}")
    ResponseEntity<ShiftView> getShift(@PathVariable UUID shiftId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(shifts.getShift(shiftId));
    }

    @PostMapping(path = "/api/staff/v1/shifts/{shiftId}/close", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ShiftCloseView> closeShift(@PathVariable UUID shiftId, @RequestBody CloseShiftBody body) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(shifts.closeShift(shiftId, body.toCommand()));
    }

    @PostMapping(path = "/api/staff/v1/shifts/{shiftId}/variance-approval",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ShiftView> approveVariance(@PathVariable UUID shiftId,
            @RequestBody ApproveVarianceBody body) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(shifts.approveVariance(shiftId, body.toCommand()));
    }

    @PostMapping(path = "/api/staff/v1/shifts/{shiftId}/cash-movements",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<CashMovementView> recordCashMovement(@PathVariable UUID shiftId,
            @RequestBody CashMovementBody body) {
        ShiftService.Recorded recorded = shifts.recordMovement(shiftId, body.toCommand());
        return ResponseEntity.status(recorded.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(recorded.movement());
    }

    /** No {@code Location} header: an X-read has no URL of its own, because nothing was stored. */
    @PostMapping("/api/staff/v1/shifts/{shiftId}/x-reads")
    ResponseEntity<RegisterReadView> takeXRead(@PathVariable UUID shiftId) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(shifts.takeXRead(shiftId));
    }

    /** Which drawer is being opened and the float counted into it. An absent register means the only one. */
    record OpenShiftBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID registerId,
            long openingFloatCentavos) {

        OpenShiftCommand toCommand() {
            return new OpenShiftCommand(clientRequestId, registerId, openingFloatCentavos);
        }
    }

    /** What was counted out of the drawer, and an optional note. */
    record CloseShiftBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            long countedCentavos, String note) {

        CloseShiftCommand toCommand() {
            return new CloseShiftCommand(clientRequestId, countedCentavos, note);
        }
    }

    record ApproveVarianceBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            String note) {

        ApproveVarianceCommand toCommand() {
            return new ApproveVarianceCommand(clientRequestId, note);
        }
    }

    /** One drawer movement, with the manager's token when a cashier needed one. */
    record CashMovementBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            CashMovementKind kind, long amountCentavos, CashMovementReason reasonCode, String note,
            String managerOverrideToken) {

        CashMovementCommand toCommand() {
            return new CashMovementCommand(clientRequestId, kind, amountCentavos, reasonCode, note,
                    managerOverrideToken);
        }
    }
}
