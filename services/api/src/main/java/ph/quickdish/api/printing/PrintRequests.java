package ph.quickdish.api.printing;

import java.util.UUID;

/** What the printing routes take. Every write carries the caller's own request key, so a double tap replays. */
public final class PrintRequests {

    private PrintRequests() {
    }

    /**
     * Pairing a printer to a register, or repairing or retiring one.
     *
     * @param printerId null pairs a new printer; present repairs or retires the one it names
     * @param stationId only a {@code KITCHEN} printer may name one, and a kitchen printer that names none takes
     *        every station's tickets
     * @param active null means true, so a pairing that says nothing about retirement is a live printer
     */
    public record SaveRegisterPrinterCommand(UUID clientRequestId, UUID printerId, PrinterRole role,
            PrinterPaper paper, PrinterTransport transport, UUID stationId, String deviceLabel, Boolean active) {
    }

    /**
     * A document to send to one register's printer.
     *
     * @param stationId which station's ticket to print, when an order's work is split across boards; it chooses
     *        the paired kitchen printer and is not part of the job record, which names the whole order
     */
    public record QueuePrintJobCommand(UUID clientRequestId, UUID registerId, PrintJobKind kind, UUID receiptId,
            UUID orderId, UUID stationId) {
    }

    /** What the printer did, as the browser reports it. */
    public record PrintJobResultCommand(UUID clientRequestId, PrintJobState state, String errorCode) {
    }

    /** Sending a failed or offline document again. It produces no new document and no new number. */
    public record RetryPrintJobCommand(UUID clientRequestId) {
    }
}
