package ph.quickdish.api.shift;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.identity.OverrideService;
import ph.quickdish.api.identity.StaffPermission;
import ph.quickdish.api.identity.StaffPermissions;
import ph.quickdish.api.offline.OfflineCommandStore;
import ph.quickdish.api.shift.ShiftReadQuery.Scope;
import ph.quickdish.api.shift.ShiftRequests.ApproveVarianceCommand;
import ph.quickdish.api.shift.ShiftRequests.CashMovementCommand;
import ph.quickdish.api.shift.ShiftRequests.CloseShiftCommand;
import ph.quickdish.api.shift.ShiftRequests.OpenShiftCommand;
import ph.quickdish.api.shift.ShiftViews.CashMovementView;
import ph.quickdish.api.shift.ShiftViews.CurrentShiftView;
import ph.quickdish.api.shift.ShiftViews.DrawerBlockView;
import ph.quickdish.api.shift.ShiftViews.RegisterReadKind;
import ph.quickdish.api.shift.ShiftViews.RegisterReadView;
import ph.quickdish.api.shift.ShiftViews.ShiftActor;
import ph.quickdish.api.shift.ShiftViews.ShiftCloseView;
import ph.quickdish.api.shift.ShiftViews.ShiftPageView;
import ph.quickdish.api.shift.ShiftViews.ShiftView;

/**
 * The drawer: opening a shift on a named register with a declared float, moving cash into and out of it, counting
 * it blind, closing it, approving what the count found, and taking an X-read of it.
 *
 * <p>Every one of those acts belongs to one register. A restaurant may run several, each with its own float, its
 * own movements, its own count and its own variance, and the partial unique index allows exactly one open shift
 * per drawer rather than one per restaurant, so two counters can trade at the same time without waiting behind
 * each other's lock. The manager's Z-read is what adds them back together.
 *
 * <p>Two rules shape everything here. The count is blind: no response states the expected drawer total until a
 * count has been submitted, because a count typed against a number on screen is not a count. And a close always
 * succeeds and always records the count: a variance beyond tolerance leaves the shift closed and unapproved rather
 * than refusing the close, since the drawer holds what it holds and a refused close would leave a shift open while
 * the money is already in a bag.
 */
@Service
public class ShiftService {

    private static final Logger LOG = LoggerFactory.getLogger(ShiftService.class);

    /** What the drawer may be opened with and counted at, which the database checks again. */
    private static final long FLOAT_MAX = 100_000_000L;
    private static final long COUNT_MAX = 1_000_000_000L;
    private static final long MOVEMENT_MAX = 100_000_000L;
    private static final int NOTE_MAX = 280;
    private static final int PAGE_SIZE_MAX = 100;
    private static final int PAGE_SIZE_DEFAULT = 20;

    private final ShiftRepository shifts;
    private final CashMovementRepository movements;
    private final ZReadRepository zReads;
    private final ShiftReadQuery query;
    private final RegisterReads reads;
    private final RegisterLookup registers;
    private final OverrideService overrides;
    private final OfflineCommandStore offlineCommands;
    private final AuditTrail audit;
    private final Clock clock;

    ShiftService(ShiftRepository shifts, CashMovementRepository movements, ZReadRepository zReads,
            ShiftReadQuery query, RegisterReads reads, RegisterLookup registers, OverrideService overrides,
            OfflineCommandStore offlineCommands, AuditTrail audit, Clock clock) {
        this.shifts = shifts;
        this.movements = movements;
        this.zReads = zReads;
        this.query = query;
        this.reads = reads;
        this.registers = registers;
        this.overrides = overrides;
        this.offlineCommands = offlineCommands;
        this.audit = audit;
        this.clock = clock;
    }

    // ------------------------------------------------------------------------------------ open and close

    /**
     * Opens one named drawer and records which register it is, who opened it, when, and the float they counted
     * into it. A body that names no register means the restaurant's single live one, which is what a console
     * written before drawers had names sends.
     *
     * @throws ApiProblemException {@code 400 cash-count-invalid} for a float outside its bounds; {@code 404} for a
     *         register this restaurant does not have; {@code 409 register-not-active} for a retired one;
     *         {@code 409 shift-already-open} when that drawer is already trading; {@code 409 business-day-locked}
     *         when a Z-read has already closed today
     */
    @PreAuthorize("hasAuthority('PERM_SHIFT_OPEN')")
    @Transactional
    public Opened openShift(OpenShiftCommand command) {
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();

        Optional<Shift> replay = shifts.findByRestaurantIdAndOpenRequestId(tenant.value(),
                command.clientRequestId());
        if (replay.isPresent()) {
            LOG.debug("Shift open replayed");
            return new Opened(view(tenant, replay.get()), true);
        }
        requireAmount(command.openingFloatCentavos(), 0, FLOAT_MAX,
                "Enter an opening float between PHP 0.00 and PHP 1,000,000.00.");
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        LocalDate businessDate = BusinessDay.of(now);
        requireDayUnlocked(tenant, businessDate);

        // Which drawer is being opened, locked for the rest of this transaction so a retirement cannot land
        // between this and the insert. A body that names none means the restaurant's single live register, which
        // is the drawer this product has always had and the one V41 gave every existing restaurant.
        RegisterLookup.RegisterRef register = command.registerId() == null
                ? registers.resolveDefault(tenant)
                : registers.requireActive(tenant, command.registerId());
        shifts.findOpenByRestaurantIdAndRegisterId(tenant.value(), register.id()).ifPresent(open -> {
            LOG.info("Shift open refused: this register is already trading registerId={}", register.id());
            throw ShiftRules.shiftAlreadyOpen(query.staffDisplayName(tenant, open.getOpenedBy()));
        });

        Shift shift;
        try {
            shift = shifts.saveAndFlush(Shift.open(tenant, register.id(), businessDate, actor,
                    command.openingFloatCentavos(), command.clientRequestId(), now));
        } catch (DataIntegrityViolationException conflict) {
            // The partial unique index settled a race two reads could not: somebody else opened this same drawer
            // between the check above and this insert.
            LOG.info("Shift open refused by the one-open-shift key");
            throw ShiftRules.shiftAlreadyOpen(null);
        }
        audit.record(AuditEvent.SHIFT_OPENED, shift.getId(), businessDate.toString(),
                AuditDetails.of(AuditEvent.SHIFT_OPENED)
                        .centavos("openingFloatCentavos", command.openingFloatCentavos())
                        .text("businessDate", businessDate.toString())
                        .build(),
                command.clientRequestId(), null);
        LOG.info("Shift opened shiftId={} registerId={} openingFloatCentavos={}", shift.getId(), register.id(),
                command.openingFloatCentavos());
        return new Opened(view(tenant, shift), false);
    }

    /**
     * Counts the drawer and closes the shift. The response is the first place the expected figure appears, which
     * is what makes the count blind.
     *
     * @throws ApiProblemException {@code 400 cash-count-invalid} for a count outside its bounds; {@code 404} for a
     *         shift this restaurant does not have; {@code 409 shift-not-closable} for one that is already closed
     */
    @PreAuthorize("hasAuthority('PERM_SHIFT_CLOSE')")
    @Transactional
    public ShiftCloseView closeShift(UUID shiftId, CloseShiftCommand command) {
        Objects.requireNonNull(shiftId, "shiftId");
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        // A close with a count and a close with none are one endpoint, so the second permission is checked here
        // rather than on the route. No role holds one without the other, which makes this a guard against a
        // future matrix edit rather than a live branch.
        requireHeld(StaffPermission.CASH_COUNT_SUBMIT);
        UUID actor = CurrentStaff.current().userId();

        Optional<Shift> replay = shifts.findByRestaurantIdAndCloseRequestId(tenant.value(),
                command.clientRequestId());
        if (replay.isPresent()) {
            Shift closed = replay.get();
            if (!closed.getId().equals(shiftId)) {
                throw ShiftRules.requestKeyReused();
            }
            LOG.debug("Shift close replayed");
            return closeView(tenant, closed);
        }
        requireAmount(command.countedCentavos(), 0, COUNT_MAX,
                "Enter a counted total between PHP 0.00 and PHP 10,000,000.00.");
        String note = note(command.note());
        Shift shift = shifts.findByRestaurantIdAndId(tenant.value(), shiftId)
                .orElseThrow(ShiftRules::notFound);
        if (shift.getStatus() != ShiftStatus.OPEN) {
            LOG.info("Shift close refused: the shift is {}", shift.getStatus());
            throw ShiftRules.shiftNotClosable("This shift is already closed. Read it to see its count.");
        }
        // The open shift's row lock is this drawer's serialisation point: a tender that observed the shift open
        // holds this row until it commits, so nothing can land in the drawer after the count was taken. It is
        // taken per register, so counting one drawer never blocks a sale at another.
        Shift locked = shifts.lockOpenByRestaurantIdAndRegisterId(tenant.value(), shift.getRegisterId())
                .orElseThrow(() -> ShiftRules.shiftNotClosable(
                        "This shift is already closed. Read it to see its count."));
        if (!locked.getId().equals(shiftId)) {
            throw ShiftRules.shiftNotClosable("Another shift is the open one. Close that one instead.");
        }
        // Under the drawer's own lock, so nothing can queue up behind the check: a register with acts it took
        // offline and has not replayed cannot be counted, because the expected total would be missing money the
        // till is holding. The terminal syncs first, and the close then states a figure that is true.
        requireNothingUnsynced(tenant, locked.getRegisterId());

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long expected = query.drawerOfShift(tenant, shiftId).expectedCentavos();
        locked.close(actor, command.countedCentavos(), expected, note, command.clientRequestId(), now);
        Shift closed = shifts.saveAndFlush(locked);
        long variance = Objects.requireNonNull(closed.getVarianceCentavos(), "variance");
        boolean withinTolerance = CashDrawerPolicy.withinTolerance(variance);

        audit.record(AuditEvent.SHIFT_CLOSED, shiftId, closed.getBusinessDate().toString(),
                AuditDetails.of(AuditEvent.SHIFT_CLOSED)
                        .centavos("expectedCentavos", expected)
                        .centavos("countedCentavos", command.countedCentavos())
                        .centavos("varianceCentavos", variance)
                        .build(),
                command.clientRequestId(), null);
        // The close and the count are two acts in an auditor's reading even when one request performs both.
        audit.record(AuditEvent.CASH_COUNT_RECORDED, shiftId, closed.getBusinessDate().toString(),
                AuditDetails.of(AuditEvent.CASH_COUNT_RECORDED)
                        .centavos("countedCentavos", command.countedCentavos())
                        .centavos("varianceCentavos", variance)
                        .flag("withinTolerance", withinTolerance)
                        .build(),
                command.clientRequestId(), null);
        if (!withinTolerance) {
            LOG.warn("Shift closed with a variance beyond tolerance shiftId={} varianceCentavos={}", shiftId,
                    variance);
        } else {
            LOG.info("Shift closed shiftId={} varianceCentavos={}", shiftId, variance);
        }
        return closeView(tenant, closed);
    }

    /**
     * Approves a closed shift's recorded over or short. It is a review of a figure that is already stored, never a
     * gate on storing it, and it cannot change the figure.
     *
     * @throws ApiProblemException {@code 404} for a shift this restaurant does not have;
     *         {@code 409 shift-not-closable} for an open one; {@code 409 variance-not-pending} when there is
     *         nothing to approve
     */
    @PreAuthorize("hasAuthority('PERM_CASH_VARIANCE_APPROVE')")
    @Transactional
    public ShiftView approveVariance(UUID shiftId, ApproveVarianceCommand command) {
        Objects.requireNonNull(shiftId, "shiftId");
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        UUID manager = CurrentStaff.current().userId();

        Shift shift = shifts.findByRestaurantIdAndId(tenant.value(), shiftId).orElseThrow(ShiftRules::notFound);
        if (shift.getStatus() != ShiftStatus.CLOSED) {
            throw ShiftRules.shiftNotClosable("This shift is still open. Close it before approving its count.");
        }
        if (!shift.varianceWaiting()) {
            LOG.info("Variance approval refused: nothing is waiting for it");
            throw ShiftRules.varianceNotPending();
        }
        shift.approveVariance(manager, clock.instant().truncatedTo(ChronoUnit.MICROS));
        Shift approved = shifts.saveAndFlush(shift);
        long variance = Objects.requireNonNull(approved.getVarianceCentavos(), "variance");
        audit.record(AuditEvent.CASH_VARIANCE_APPROVED, shiftId, approved.getBusinessDate().toString(),
                AuditDetails.of(AuditEvent.CASH_VARIANCE_APPROVED)
                        .centavos("varianceCentavos", variance)
                        .build(),
                command.clientRequestId(), null);
        LOG.info("Shift variance approved shiftId={} varianceCentavos={}", shiftId, variance);
        return view(tenant, approved);
    }

    // ------------------------------------------------------------------------------------- drawer movements

    /**
     * Records a paid-in or paid-out against the open drawer. A cashier reaches it only with a manager's grant,
     * which is why the token is part of the body and why a member who holds the permission outright is never
     * prompted.
     *
     * @throws ApiProblemException {@code 403 override-required} or {@code override-invalid} for a cashier without
     *         a sound grant; {@code 404} for a shift this restaurant does not have;
     *         {@code 409 shift-not-open} when the named shift is not the open one; {@code 400} for an amount
     *         outside its bounds or a missing note
     */
    @PreAuthorize("hasAnyAuthority('PERM_CASH_DRAWER_ADJUST', 'PERM_CASH_DRAWER_ADJUST_VIA_OVERRIDE')")
    @Transactional
    public Recorded recordMovement(UUID shiftId, CashMovementCommand command) {
        Objects.requireNonNull(shiftId, "shiftId");
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();

        Optional<CashMovement> replay = movements.findByRestaurantIdAndClientRequestId(tenant.value(),
                command.clientRequestId());
        if (replay.isPresent()) {
            if (!replay.get().getShiftId().equals(shiftId)) {
                throw ShiftRules.requestKeyReused();
            }
            LOG.debug("Drawer movement replayed");
            return new Recorded(movementView(tenant, replay.get()), true);
        }
        if (command.kind() == null || command.reasonCode() == null) {
            throw ShiftRules.cashCountInvalid("State the kind of movement and why the money moved.");
        }
        requireAmount(command.amountCentavos(), 1, MOVEMENT_MAX,
                "Enter an amount between PHP 0.01 and PHP 1,000,000.00.");
        String note = note(command.note());
        if (command.reasonCode().requiresNote() && note == null) {
            throw ShiftRules.cashCountInvalid("Say what the movement was for when the reason is OTHER.");
        }
        // Before the drawer is touched: a member who needs a manager should be told to fetch one, not told that
        // the shift changed.
        UUID grantId = overrides.require(StaffPermission.CASH_DRAWER_ADJUST, command.managerOverrideToken())
                .orElse(null);
        // Which drawer the named shift belongs to, so the lock below is that drawer's rather than the
        // restaurant's: a movement at one register must not wait behind another register's count.
        Shift named = shifts.findByRestaurantIdAndId(tenant.value(), shiftId).orElseThrow(() -> {
            LOG.info("Drawer movement refused: the named shift is not one of this restaurant's");
            return ShiftRules.shiftNotOpen("This shift is not the open one, so no cash can move through it.");
        });
        // The open row, locked, exactly as a cash tender takes it: a movement is drawer money like any other.
        Shift open = shifts.lockOpenByRestaurantIdAndRegisterId(tenant.value(), named.getRegisterId())
                .orElseThrow(() -> {
                    LOG.info("Drawer movement refused: no shift is open on this register");
                    return ShiftRules.shiftNotOpen(
                            "Open a shift before moving cash into or out of the drawer.");
                });
        if (!open.getId().equals(shiftId)) {
            // Including a shift closed a minute ago: its drawer has been counted, so nothing may be added to it.
            LOG.info("Drawer movement refused: the named shift is not the open one");
            throw ShiftRules.shiftNotOpen("This shift is not the open one, so no cash can move through it.");
        }

        CashMovement movement = movements.saveAndFlush(CashMovement.record(tenant, shiftId, command.kind(),
                command.amountCentavos(), command.reasonCode(), note, actor, command.clientRequestId(),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
        audit.record(AuditEvent.CASH_DRAWER_ADJUSTED, shiftId, open.getBusinessDate().toString(),
                AuditDetails.of(AuditEvent.CASH_DRAWER_ADJUSTED)
                        .text("kind", command.kind().name())
                        .centavos("amountCentavos", command.amountCentavos())
                        .text("reasonCode", command.reasonCode().name())
                        .build(),
                command.clientRequestId(), grantId);
        LOG.info("Drawer movement recorded shiftId={} kind={} amountCentavos={}", shiftId, command.kind(),
                command.amountCentavos());
        return new Recorded(movementView(tenant, movement), false);
    }

    /**
     * The same drawer movement, for one a terminal queued while it could not reach the API. It is the ordinary
     * path with the queued act's own id as the request key, so replaying a batch records nothing twice, and it
     * carries exactly the same permission check and the same manager-grant rule: an act that needed a manager at
     * the till still needs one here.
     *
     * @param clientRequestId the queued act's own id, which is what makes the replay idempotent
     * @throws ApiProblemException the refusals of {@link #recordMovement}
     */
    @PreAuthorize("hasAnyAuthority('PERM_CASH_DRAWER_ADJUST', 'PERM_CASH_DRAWER_ADJUST_VIA_OVERRIDE')")
    @Transactional
    public Recorded recordQueuedMovement(UUID shiftId, UUID clientRequestId, CashMovementKind kind,
            long amountCentavos, CashMovementReason reasonCode, String note, String managerOverrideToken) {
        return recordMovement(shiftId, new CashMovementCommand(clientRequestId, kind, amountCentavos, reasonCode,
                note, managerOverrideToken));
    }

    // --------------------------------------------------------------------------------------------- reading

    /**
     * One drawer's open shift and its live figures, or empty when that drawer is not trading. It writes nothing
     * and may be polled.
     *
     * @param registerId the drawer the terminal is standing at, or null to mean the restaurant's longest-running
     *        open shift — which on a restaurant with one drawer is the shift it has always meant
     */
    @PreAuthorize("hasAuthority('PERM_SHIFT_READ_X')")
    @Transactional(readOnly = true)
    public Optional<CurrentShiftView> currentShift(UUID registerId) {
        TenantId tenant = TenantContext.requireTenantId();
        Optional<Shift> open = registerId == null
                ? shifts.findFirstByRestaurantIdAndStatusOrderByOpenedAtAsc(tenant.value(), ShiftStatus.OPEN)
                : shifts.findOpenByRestaurantIdAndRegisterId(tenant.value(), registerId);
        return open
                .map(shift -> new CurrentShiftView(view(tenant, shift),
                        // The live card deliberately carries no expected total and no variance: a cashier
                        // counting the drawer has nothing to type against.
                        query.drawerOfShift(tenant, shift.getId())
                                .view(null, true, 0, 0)
                                .live()));
    }

    /** One shift of the signed-in restaurant, with its drawer movements. */
    @PreAuthorize("hasAuthority('PERM_SHIFT_READ_X')")
    @Transactional(readOnly = true)
    public ShiftView getShift(UUID shiftId) {
        TenantId tenant = TenantContext.requireTenantId();
        return view(tenant, shifts.findByRestaurantIdAndId(tenant.value(), shiftId)
                .orElseThrow(ShiftRules::notFound));
    }

    /** One page of the restaurant's shifts, newest first by the moment each was opened. */
    @PreAuthorize("hasAuthority('PERM_SHIFT_READ_X')")
    @Transactional(readOnly = true)
    public ShiftPageView listShifts(LocalDate from, LocalDate to, Integer page, Integer size) {
        TenantId tenant = TenantContext.requireTenantId();
        LocalDate start = from == null ? LocalDate.EPOCH : from;
        LocalDate until = to == null ? LocalDate.of(9999, 12, 31) : to;
        int pageNumber = page == null || page < 0 ? 0 : page;
        int pageSize = size == null || size < 1 ? PAGE_SIZE_DEFAULT : Math.min(size, PAGE_SIZE_MAX);
        List<ShiftView> items = shifts
                .findByRestaurantIdAndBusinessDateBetweenOrderByOpenedAtDesc(tenant.value(), start, until,
                        PageRequest.of(pageNumber, pageSize))
                .stream()
                .map(shift -> view(tenant, shift))
                .toList();
        long total = shifts.countByRestaurantIdAndBusinessDateBetween(tenant.value(), start, until);
        return new ShiftPageView(items, pageNumber, pageSize, total,
                (int) Math.ceilDiv(total, (long) pageSize));
    }

    /**
     * The X-read of one shift: its own document, over the window from when it was opened to now, or to when it was
     * closed. It allocates no number, stores no document and locks nothing, so it may be taken as often as anyone
     * wants, and taking it again for a closed shift is how a manager reviews last night.
     *
     * <p>The sales figures come from the time window and the drawer figures from the shift itself, so a shift that
     * spans midnight reports one continuous drawer.
     */
    @PreAuthorize("hasAuthority('PERM_SHIFT_READ_X')")
    @Transactional
    public RegisterReadView takeXRead(UUID shiftId) {
        Objects.requireNonNull(shiftId, "shiftId");
        TenantId tenant = TenantContext.requireTenantId();
        Shift shift = shifts.findByRestaurantIdAndId(tenant.value(), shiftId).orElseThrow(ShiftRules::notFound);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant until = shift.getClosedAt() == null || shift.getClosedAt().isAfter(now)
                ? now
                : shift.getClosedAt();
        ShiftReadQuery.Unattributed unattributed = query.unattributedCash(tenant, shift.getOpenedAt(), until);
        DrawerBlockView drawer = query.drawerOfShift(tenant, shiftId)
                .view(shift.getCountedCentavos(), shift.varianceApproved(), unattributed.count(),
                        unattributed.amountCentavos());
        RegisterReadView document = reads.compose(tenant, RegisterReadKind.X, shiftId, shift.getOpenedAt(), until,
                new Scope.Window(shift.getOpenedAt(), until), drawer,
                actor(tenant, CurrentStaff.current().userId()), now).document();
        audit.record(AuditEvent.X_READ_TAKEN, shiftId, shift.getBusinessDate().toString(),
                AuditDetails.of(AuditEvent.X_READ_TAKEN)
                        .centavos("netSalesCentavos", document.sales().netSalesCentavos())
                        .centavos("expectedDrawerCentavos", drawer.expectedCentavos())
                        .build());
        LOG.info("X-read taken shiftId={}", shiftId);
        return document;
    }

    // -------------------------------------------------------------------------------------------- plumbing

    /**
     * Refuses an act on a drawer that still has cash acts a terminal took offline and has not replayed. The
     * message names how many, because "sync first" without a number is advice a cashier cannot act on.
     */
    private void requireNothingUnsynced(TenantId tenant, UUID registerId) {
        long unsynced = offlineCommands.unsyncedFor(tenant, registerId);
        if (unsynced > 0) {
            LOG.info("Shift close refused: this register has unsynced offline acts count={}", unsynced);
            throw ShiftRules.offlineCommandsUnsynced(unsynced);
        }
    }

    /** Whether a Z-read has already closed this date or a later one, which no new shift may trade into. */
    private void requireDayUnlocked(TenantId tenant, LocalDate businessDate) {
        zReads.findFirstByRestaurantIdOrderByBusinessDateDesc(tenant.value()).ifPresent(last -> {
            if (!businessDate.isAfter(last.getBusinessDate())) {
                LOG.info("Shift open refused: the business day is locked");
                throw ShiftRules.businessDayLocked("The Z-read for " + last.getBusinessDate()
                        + " has closed that day. A shift can only be opened once the date has moved past it.");
            }
        });
    }

    private void requireHeld(StaffPermission permission) {
        if (!StaffPermissions.holds(CurrentStaff.current().roles(), permission)) {
            LOG.info("Act refused: {} is not held by this account", permission);
            throw new ApiProblemException(HttpStatus.FORBIDDEN, "Your account can't do that.");
        }
    }

    private static void requireAmount(long centavos, long min, long max, String message) {
        if (centavos < min || centavos > max) {
            throw ShiftRules.cashCountInvalid(message);
        }
    }

    private static String note(String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        String trimmed = note.strip();
        if (trimmed.length() > NOTE_MAX) {
            throw ShiftRules.cashCountInvalid("Keep the note to 280 characters.");
        }
        if (trimmed.chars().anyMatch(Character::isISOControl)) {
            throw ShiftRules.cashCountInvalid("The note must not contain control characters.");
        }
        return trimmed;
    }

    ShiftActor actor(TenantId tenant, UUID staffId) {
        return staffId == null ? null : new ShiftActor(staffId, query.staffDisplayName(tenant, staffId));
    }

    private ShiftView view(TenantId tenant, Shift shift) {
        Long variance = shift.getVarianceCentavos();
        // One query for every approving manager of this shift's movements, rather than one per movement: a
        // drawer that was corrected a dozen times would otherwise read a dozen times.
        Map<UUID, ShiftActor> approvers = query.movementApprovers(tenant, shift.getId());
        return new ShiftView(shift.getId(), shift.getRegisterId(),
                query.registerName(tenant, shift.getRegisterId()), shift.getBusinessDate(), shift.getStatus(),
                actor(tenant, shift.getOpenedBy()), shift.getOpenedAt(), shift.getOpeningFloatCentavos(),
                actor(tenant, shift.getClosedBy()), shift.getClosedAt(), shift.getCountedCentavos(),
                shift.getExpectedCentavos(), variance,
                variance == null ? null : CashDrawerPolicy.withinTolerance(variance), shift.varianceApproved(),
                actor(tenant, shift.getVarianceApprovedBy()), shift.getVarianceApprovedAt(),
                shift.getCloseNote(),
                movements.findByRestaurantIdAndShiftIdOrderByCreatedAtAsc(tenant.value(), shift.getId()).stream()
                        .map(movement -> movementView(tenant, movement, approvers.get(movement.getId())))
                        .toList(),
                ShiftViews.CURRENCY);
    }

    private ShiftCloseView closeView(TenantId tenant, Shift shift) {
        ShiftReadQuery.Unattributed unattributed = query.unattributedCash(tenant, shift.getOpenedAt(),
                shift.getClosedAt());
        return ShiftCloseView.of(view(tenant, shift), query.drawerOfShift(tenant, shift.getId())
                .view(shift.getCountedCentavos(), shift.varianceApproved(), unattributed.count(),
                        unattributed.amountCentavos()));
    }

    /**
     * One movement as the drawer record holds it, with the manager who authorised it when one did.
     *
     * <p>{@code cash_movements} has no approver column and will not grow one: the row is append-only and a
     * migration on it is the one thing this feature promised not to do. The manager is read from the trail
     * instead, where an override already lives — the {@code CASH_DRAWER_ADJUSTED} row of this movement's request
     * key names the grant, and the grant names the manager. A movement a cashier made under their own permission
     * has no grant and so no approver, which is the honest answer rather than a null the console cannot explain.
     */
    private CashMovementView movementView(TenantId tenant, CashMovement movement) {
        return movementView(tenant, movement,
                query.movementApprover(tenant, movement.getClientRequestId()).orElse(null));
    }

    private CashMovementView movementView(TenantId tenant, CashMovement movement, ShiftActor approvedBy) {
        return new CashMovementView(movement.getId(), movement.getKind(), movement.getAmountCentavos(),
                movement.getReasonCode(), movement.getNote(), actor(tenant, movement.getActorId()), approvedBy,
                movement.getCreatedAt(), ShiftViews.CURRENCY);
    }

    /** An opened shift, and whether the answer is a replay of a request key that already opened it. */
    public record Opened(ShiftView shift, boolean replayed) {
    }

    /** A recorded movement, and whether the answer is a replay. */
    public record Recorded(CashMovementView movement, boolean replayed) {
    }
}
