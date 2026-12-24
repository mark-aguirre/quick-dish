package ph.quickdish.api.printing;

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
import ph.quickdish.api.ordering.CanonicalUuidDeserializer;
import ph.quickdish.api.printing.PrintRequests.PrintJobResultCommand;
import ph.quickdish.api.printing.PrintRequests.QueuePrintJobCommand;
import ph.quickdish.api.printing.PrintRequests.RetryPrintJobCommand;
import ph.quickdish.api.printing.PrintRequests.SaveRegisterPrinterCommand;
import ph.quickdish.api.printing.PrintViews.PrintJobView;
import ph.quickdish.api.printing.PrintViews.RegisterPrinterListView;
import ph.quickdish.api.printing.PrintViews.RegisterPrinterView;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * The printers a register has, and the documents sent to them. Transport only: the restaurant comes from the
 * verified access token, and one printer operation covers pairing, repairing and retiring, told apart by whether
 * the body names a printer.
 *
 * <p>A receipt job and a kitchen ticket job are dispatched to two different service methods, because they are
 * held under two different permissions: a receipt copy is the act an auditor asks about, and a ticket is kitchen
 * work. Nothing here is cached: the settings screen has to see a device paired a moment ago, and a job's state is
 * the one fact a cashier is waiting on.
 */
@RestController
class StaffPrintController {

    private final RegisterPrinterService printers;
    private final PrintJobService jobs;

    StaffPrintController(RegisterPrinterService printers, PrintJobService jobs) {
        this.printers = printers;
        this.jobs = jobs;
    }

    @GetMapping("/api/staff/v1/registers/{registerId}/printers")
    ResponseEntity<RegisterPrinterListView> listPrinters(@PathVariable UUID registerId) {
        return noStore(printers.list(registerId));
    }

    @PostMapping(path = "/api/staff/v1/registers/{registerId}/printers",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RegisterPrinterView> savePrinter(@PathVariable UUID registerId,
            @RequestBody SavePrinterBody body) {
        RegisterPrinterService.Saved saved = printers.save(registerId, body.toCommand());
        return ResponseEntity.status(saved.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore())
                .body(saved.printer());
    }

    @PostMapping(path = "/api/staff/v1/print-jobs", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PrintJobView> queuePrintJob(@RequestBody QueueJobBody body) {
        QueuePrintJobCommand command = body.toCommand();
        PrintJobService.Queued queued = command.kind() == PrintJobKind.KITCHEN_TICKET
                ? jobs.queueKitchenTicket(command)
                : jobs.queueReceipt(command);
        return ResponseEntity.status(queued.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore())
                .body(queued.job());
    }

    @PostMapping(path = "/api/staff/v1/print-jobs/{printJobId}/result",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PrintJobView> reportPrintJobResult(@PathVariable UUID printJobId,
            @RequestBody JobResultBody body) {
        return noStore(jobs.reportResult(printJobId, body.toCommand()));
    }

    @PostMapping(path = "/api/staff/v1/print-jobs/{printJobId}/retry",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PrintJobView> retryPrintJob(@PathVariable UUID printJobId, @RequestBody RetryBody body) {
        return noStore(jobs.retry(printJobId, body.toCommand()));
    }

    /** A pairing, and the id of the printer being changed when this is not a new one. */
    record SavePrinterBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID printerId, PrinterRole role,
            PrinterPaper paper, PrinterTransport transport,
            @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID stationId, String deviceLabel,
            Boolean active) {

        SaveRegisterPrinterCommand toCommand() {
            return new SaveRegisterPrinterCommand(clientRequestId, printerId, role, paper, transport, stationId,
                    deviceLabel, active);
        }
    }

    /** A document to print: the drawer that prints it, its kind, and the receipt or order it names. */
    record QueueJobBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID registerId, PrintJobKind kind,
            @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID receiptId,
            @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID orderId,
            @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID stationId) {

        QueuePrintJobCommand toCommand() {
            return new QueuePrintJobCommand(clientRequestId, registerId, kind, receiptId, orderId, stationId);
        }
    }

    /** What the device did. {@code QUEUED} is not reportable: it is the state the job was accepted in. */
    record JobResultBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            PrintJobState state, String errorCode) {

        PrintJobResultCommand toCommand() {
            return new PrintJobResultCommand(clientRequestId, state, errorCode);
        }
    }

    record RetryBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId) {

        RetryPrintJobCommand toCommand() {
            return new RetryPrintJobCommand(clientRequestId);
        }
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
