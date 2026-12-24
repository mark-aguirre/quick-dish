package ph.quickdish.api.printing;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One printer paired to one register. It is a pairing and not a device record: the browser holds the WebSerial or
 * WebUSB handle, and this row is what the pairing means — which drawer it belongs to, whether it prints receipts
 * or kitchen tickets, how wide its paper is and, for a kitchen printer, whose tickets it takes.
 *
 * <p>{@code deviceLabel} is the name a person reads on the settings screen ("Counter 1 - Epson"), never a serial
 * number and never a device path.
 */
@Entity
@Table(name = "register_printers")
class RegisterPrinter implements TenantScoped {

    @Id
    @Column(updatable = false)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "register_id", nullable = false, updatable = false)
    private UUID registerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false)
    private PrinterRole role;

    @Convert(converter = PrinterPaperConverter.class)
    @Column(nullable = false, length = 4)
    private PrinterPaper paper;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private PrinterTransport transport;

    @Column(name = "station_id")
    private UUID stationId;

    @Column(name = "device_label", nullable = false, length = 60)
    private String deviceLabel;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected RegisterPrinter() {
    }

    static RegisterPrinter pair(TenantId tenant, UUID registerId, PrinterRole role, PrinterPaper paper,
            PrinterTransport transport, UUID stationId, String deviceLabel, boolean active, Instant now) {
        RegisterPrinter printer = new RegisterPrinter();
        printer.id = UUID.randomUUID();
        printer.restaurantId = tenant.value();
        printer.registerId = registerId;
        printer.role = role;
        printer.paper = paper;
        printer.transport = transport;
        printer.stationId = stationId;
        printer.deviceLabel = deviceLabel;
        printer.active = active;
        printer.createdAt = now;
        printer.updatedAt = now;
        return printer;
    }

    /**
     * Repairs or retires this printer. The role never changes: a receipt printer that becomes a kitchen printer
     * is a different pairing, and keeping the role fixed is what makes the slot keys mean one thing.
     */
    void repair(PrinterPaper paper, PrinterTransport transport, UUID stationId, String deviceLabel, boolean active,
            Instant now) {
        this.paper = paper;
        this.transport = transport;
        this.stationId = stationId;
        this.deviceLabel = deviceLabel;
        this.active = active;
        this.updatedAt = now;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getRegisterId() {
        return registerId;
    }

    PrinterRole getRole() {
        return role;
    }

    PrinterPaper getPaper() {
        return paper;
    }

    PrinterTransport getTransport() {
        return transport;
    }

    UUID getStationId() {
        return stationId;
    }

    String getDeviceLabel() {
        return deviceLabel;
    }

    boolean isActive() {
        return active;
    }

    Instant getUpdatedAt() {
        return updatedAt;
    }
}
