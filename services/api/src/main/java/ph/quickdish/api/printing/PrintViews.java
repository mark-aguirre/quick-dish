package ph.quickdish.api.printing;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.payment.StaffPaymentViews.CashCollector;

/** What the printing routes answer with. No view carries a serial number, a device path or a document. */
public final class PrintViews {

    private PrintViews() {
    }

    /**
     * One printer paired to one register.
     *
     * @param stationName the station's name as it stands now, for a kitchen printer that names one; a renamed
     *        station reads as its current name, because this is configuration rather than a frozen document
     */
    public record RegisterPrinterView(UUID id, UUID registerId, PrinterRole role, PrinterPaper paper,
            PrinterTransport transport, UUID stationId, String stationName, String deviceLabel, boolean active,
            Instant updatedAt) {
    }

    /** One register's printers, retired ones included. */
    public record RegisterPrinterListView(List<RegisterPrinterView> items) {
    }

    /**
     * One attempt to produce one document.
     *
     * @param lastErrorCode a stable code such as {@code DEVICE_NOT_FOUND}; only a failed job carries one
     */
    public record PrintJobView(UUID id, UUID registerId, PrintJobKind kind, PrintJobState state, int attempts,
            String lastErrorCode, UUID receiptId, UUID orderId, CashCollector requestedBy, Instant createdAt,
            Instant updatedAt) {
    }
}
