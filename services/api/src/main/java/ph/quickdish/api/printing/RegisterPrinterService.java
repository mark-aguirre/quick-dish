package ph.quickdish.api.printing;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.kitchen.StationQuery;
import ph.quickdish.api.printing.PrintRequests.SaveRegisterPrinterCommand;
import ph.quickdish.api.printing.PrintViews.RegisterPrinterListView;
import ph.quickdish.api.printing.PrintViews.RegisterPrinterView;
import ph.quickdish.api.shift.RegisterLookup;

/**
 * The printers paired to a register: listing them, pairing one, repairing one and retiring one.
 *
 * <p>A printer is configuration, not a device record. The browser holds the WebSerial or WebUSB handle, and a row
 * here says what the pairing means, so nothing stored carries a serial number or a device path. A register with
 * no paired device is still configurable: {@code BROWSER} is the declared fallback transport, which is the hidden
 * iframe and the browser's own print dialog the kitchen board has always used.
 *
 * <p>A printer is retired rather than deleted, because a job already queued names the drawer it was raised for.
 * Idempotency is read from the trail rather than from a column of its own, exactly as a register's own save does:
 * a pairing carries no request key — it is configuration, not a money row — so a replayed save finds the
 * {@code PRINTER_CONFIGURED} row that key already wrote and answers with the printer it named.
 */
@Service
public class RegisterPrinterService {

    private static final Logger LOG = LoggerFactory.getLogger(RegisterPrinterService.class);

    /** What the column takes, checked here so the refusal is a sentence rather than a constraint violation. */
    private static final int LABEL_MAX = 60;

    /** The most printers one restaurant may pair. A bound so a typo cannot fill the settings screen. */
    static final int PRINTER_MAX = 100;

    private final RegisterPrinterRepository printers;
    private final RegisterLookup registers;
    private final StationQuery stations;
    private final AuditTrail audit;
    private final Clock clock;

    RegisterPrinterService(RegisterPrinterRepository printers, RegisterLookup registers, StationQuery stations,
            AuditTrail audit, Clock clock) {
        this.printers = printers;
        this.registers = registers;
        this.stations = stations;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * Every printer paired to one register, retired ones included.
     *
     * @throws ApiProblemException {@code 404} when the restaurant has no such register
     */
    @PreAuthorize("hasAuthority('PERM_PRINTER_READ')")
    @Transactional(readOnly = true)
    public RegisterPrinterListView list(UUID registerId) {
        TenantId tenant = TenantContext.requireTenantId();
        Objects.requireNonNull(registerId, "registerId");
        registers.find(tenant, registerId).orElseThrow(PrintRules::notFound);
        List<RegisterPrinterView> items = new ArrayList<>();
        for (RegisterPrinter printer : printers
                .findByRestaurantIdAndRegisterIdOrderByRoleAscDeviceLabelAsc(tenant.value(), registerId)) {
            items.add(view(tenant, printer));
        }
        return new RegisterPrinterListView(List.copyOf(items));
    }

    /**
     * The receipt printer a register prints its receipts on, or empty when it has none paired. The receipt paths
     * ask it before they auto-print: a register with no device still queues its job, which is reported
     * {@code OFFLINE} rather than failed, because the document is printable once a device returns.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<RegisterPrinterView> receiptPrinterOf(TenantId tenant, UUID registerId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(registerId, "registerId");
        return printers.findByRestaurantIdAndRegisterIdOrderByRoleAscDeviceLabelAsc(tenant.value(), registerId)
                .stream()
                .filter(printer -> printer.isActive() && printer.getRole() == PrinterRole.RECEIPT)
                .findFirst()
                .map(printer -> view(tenant, printer));
    }

    /**
     * Pairs a printer to a register, or repairs or retires one. {@code printerId} tells the two apart.
     *
     * @throws ApiProblemException {@code 400 printer-label-invalid} for a label the column would refuse;
     *         {@code 404} for a register or printer this restaurant does not have;
     *         {@code 409 printer-slot-taken}, {@code 409 printer-station-invalid} or
     *         {@code 409 register-not-active}
     */
    @PreAuthorize("hasAuthority('PERM_PRINTER_WRITE')")
    @Transactional
    public Saved save(UUID registerId, SaveRegisterPrinterCommand command) {
        Objects.requireNonNull(registerId, "registerId");
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        if (command.clientRequestId() == null || command.role() == null || command.paper() == null
                || command.transport() == null) {
            throw PrintRules.invalid(
                    "Name the printer's work, its paper width, how it is connected and the request it belongs to.");
        }
        Optional<UUID> replay = audit.subjectOf(AuditEvent.PRINTER_CONFIGURED, command.clientRequestId());
        if (replay.isPresent()) {
            LOG.debug("Printer save replayed");
            return new Saved(view(tenant, printers.findByRestaurantIdAndId(tenant.value(), replay.get())
                    .orElseThrow(PrintRules::notFound)), false);
        }
        // Locked for the rest of this transaction, so a retirement cannot land between the check that the drawer
        // is live and the pairing that depends on it.
        registers.requireActive(tenant, registerId);
        String label = label(command.deviceLabel());
        UUID stationId = station(tenant, command.role(), command.stationId());
        return command.printerId() == null
                ? new Saved(pair(tenant, registerId, label, stationId, command), true)
                : new Saved(repair(tenant, registerId, label, stationId, command), false);
    }

    // ---------------------------------------------------------------------------------------------- the acts

    private RegisterPrinterView pair(TenantId tenant, UUID registerId, String label, UUID stationId,
            SaveRegisterPrinterCommand command) {
        if (printers.countByRestaurantId(tenant.value()) >= PRINTER_MAX) {
            LOG.info("Printer refused: the restaurant already holds the most it may");
            throw PrintRules.printerSlotTaken();
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        RegisterPrinter paired = write(() -> printers.saveAndFlush(RegisterPrinter.pair(tenant, registerId,
                command.role(), command.paper(), command.transport(), stationId, label, active(command), now)));
        record(paired, List.of(), command.clientRequestId());
        LOG.info("Printer paired role={} paper={} transport={}", paired.getRole(), paired.getPaper().wire(),
                paired.getTransport());
        return view(tenant, paired);
    }

    private RegisterPrinterView repair(TenantId tenant, UUID registerId, String label, UUID stationId,
            SaveRegisterPrinterCommand command) {
        RegisterPrinter printer = printers.findByRestaurantIdAndId(tenant.value(), command.printerId())
                .orElseThrow(PrintRules::notFound);
        if (!printer.getRegisterId().equals(registerId)) {
            // A printer paired to another of this restaurant's drawers answers the same 404 an unknown one does.
            LOG.info("Printer refused: it belongs to another register");
            throw PrintRules.notFound();
        }
        if (printer.getRole() != command.role()) {
            throw PrintRules.printerStationInvalid(
                    "A printer keeps the work it was paired for. Retire this one and pair a new printer.");
        }
        boolean live = active(command);
        List<String> changed = new ArrayList<>();
        if (printer.getPaper() != command.paper()) {
            changed.add("paper");
        }
        if (printer.getTransport() != command.transport()) {
            changed.add("transport");
        }
        if (!Objects.equals(printer.getStationId(), stationId)) {
            changed.add("stationId");
        }
        if (!printer.getDeviceLabel().equals(label)) {
            changed.add("deviceLabel");
        }
        if (printer.isActive() != live) {
            changed.add("active");
        }
        printer.repair(command.paper(), command.transport(), stationId, label, live,
                clock.instant().truncatedTo(ChronoUnit.MICROS));
        RegisterPrinter saved = write(() -> printers.saveAndFlush(printer));
        record(saved, changed, command.clientRequestId());
        LOG.info("Printer configured active={} changedFields={}", saved.isActive(), changed);
        return view(tenant, saved);
    }

    // --------------------------------------------------------------------------------------------- plumbing

    /**
     * Saves, turning the two slot keys into the refusal they stand for. One live receipt printer per register and
     * one live kitchen printer per register per station — counting "every station" as its own slot — is a
     * database rule, and it settles a race two reads cannot.
     */
    private static RegisterPrinter write(java.util.function.Supplier<RegisterPrinter> save) {
        try {
            return save.get();
        } catch (DataIntegrityViolationException conflict) {
            LOG.info("Printer refused by a one-printer-per-slot key");
            throw PrintRules.printerSlotTaken();
        }
    }

    private void record(RegisterPrinter printer, List<String> changed, UUID clientRequestId) {
        audit.record(AuditEvent.PRINTER_CONFIGURED, printer.getId(), printer.getDeviceLabel(),
                AuditDetails.of(AuditEvent.PRINTER_CONFIGURED)
                        .names("changedFields", changed)
                        .text("role", printer.getRole().name())
                        .text("paper", printer.getPaper().wire())
                        .text("transport", printer.getTransport().name())
                        .build(),
                clientRequestId, null);
    }

    private static boolean active(SaveRegisterPrinterCommand command) {
        return command.active() == null || command.active();
    }

    /** The label as the column takes it: trimmed, present, short enough and free of control characters. */
    private static String label(String deviceLabel) {
        if (deviceLabel == null || deviceLabel.isBlank()) {
            throw PrintRules.printerLabelInvalid("Give the printer a name, such as Counter 1 - Epson.");
        }
        String trimmed = deviceLabel.strip();
        if (trimmed.length() > LABEL_MAX) {
            throw PrintRules.printerLabelInvalid("Keep the printer's name to 60 characters.");
        }
        if (trimmed.chars().anyMatch(Character::isISOControl)) {
            throw PrintRules.printerLabelInvalid("The printer's name must not contain control characters.");
        }
        return trimmed;
    }

    /**
     * The station this printer takes tickets for. Only a kitchen printer may name one, and it must be a live
     * station of this restaurant; a kitchen printer that names none takes every station's tickets, which is what
     * a restaurant with one pass does.
     */
    private UUID station(TenantId tenant, PrinterRole role, UUID stationId) {
        if (stationId == null) {
            return null;
        }
        if (role != PrinterRole.KITCHEN) {
            throw PrintRules.printerStationInvalid("Only a kitchen printer takes one station's tickets.");
        }
        if (stations.liveStationName(tenant, stationId).isEmpty()) {
            throw PrintRules.printerStationInvalid("That station is not one this restaurant prints for.");
        }
        return stationId;
    }

    private RegisterPrinterView view(TenantId tenant, RegisterPrinter printer) {
        String stationName = printer.getStationId() == null ? null
                : stations.liveStationName(tenant, printer.getStationId()).orElse(null);
        return new RegisterPrinterView(printer.getId(), printer.getRegisterId(), printer.getRole(),
                printer.getPaper(), printer.getTransport(), printer.getStationId(), stationName,
                printer.getDeviceLabel(), printer.isActive(), printer.getUpdatedAt());
    }

    /** A saved printer, and whether this request is the one that paired it. */
    public record Saved(RegisterPrinterView printer, boolean created) {
    }
}
