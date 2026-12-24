package ph.quickdish.api.shift;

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
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.shift.ShiftRequests.SaveRegisterCommand;
import ph.quickdish.api.shift.ShiftViews.RegisterListView;
import ph.quickdish.api.shift.ShiftViews.RegisterView;

/**
 * The restaurant's named drawers: listing them, adding one, renaming one and retiring one.
 *
 * <p>A register is never deleted. A retired drawer still names the shifts, payments and Z-reads it took, and its
 * name stays reserved, because reusing it would make two different drawers read as one on a report. Retiring is
 * therefore the only way out, and a drawer that is still trading refuses it: its money has not been counted yet.
 *
 * <p>Idempotency is read from the trail rather than from a column of its own. A register row carries no request
 * key — it is configuration, not a money row — so a replayed save finds the {@code REGISTER_CREATED} or
 * {@code REGISTER_UPDATED} row that key already wrote and answers with the register it named.
 */
@Service
class RegisterService {

    private static final Logger LOG = LoggerFactory.getLogger(RegisterService.class);

    /** What the column takes, checked here so the refusal is a sentence rather than a constraint violation. */
    private static final int NAME_MAX = 60;

    /** The most drawers one restaurant may hold. A bound so a typo cannot fill the chooser. */
    static final int REGISTER_MAX = 20;

    private final RegisterRepository registers;
    private final ShiftRepository shifts;
    private final AuditTrail audit;
    private final Clock clock;

    RegisterService(RegisterRepository registers, ShiftRepository shifts, AuditTrail audit, Clock clock) {
        this.registers = registers;
        this.shifts = shifts;
        this.audit = audit;
        this.clock = clock;
    }

    /** Every register of the signed-in restaurant, retired ones included, by name. */
    @PreAuthorize("hasAuthority('PERM_REGISTER_READ')")
    @Transactional(readOnly = true)
    public RegisterListView list() {
        TenantId tenant = TenantContext.requireTenantId();
        List<RegisterView> items = new ArrayList<>();
        for (Register register : registers.findByRestaurantIdOrderByNameAsc(tenant.value())) {
            items.add(view(tenant, register));
        }
        return new RegisterListView(List.copyOf(items));
    }

    /**
     * Adds a drawer, or renames or retires one. {@code registerId} tells the two apart.
     *
     * @throws ApiProblemException {@code 400 register-name-invalid} for a name the column would refuse;
     *         {@code 404} for a register this restaurant does not have; {@code 409 register-name-taken},
     *         {@code 409 register-has-open-shift} or {@code 409 register-limit-reached}
     */
    @PreAuthorize("hasAuthority('PERM_REGISTER_WRITE')")
    @Transactional
    public Saved save(SaveRegisterCommand command) {
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();

        Optional<UUID> replay = audit.subjectOf(AuditEvent.REGISTER_CREATED, command.clientRequestId())
                .or(() -> audit.subjectOf(AuditEvent.REGISTER_UPDATED, command.clientRequestId()));
        if (replay.isPresent()) {
            LOG.debug("Register save replayed");
            return new Saved(view(tenant, registers.findByRestaurantIdAndId(tenant.value(), replay.get())
                    .orElseThrow(ShiftRules::notFound)), false);
        }

        String name = name(command.name());
        return command.registerId() == null
                ? new Saved(create(tenant, name, command), true)
                : new Saved(update(tenant, name, command), false);
    }

    // -------------------------------------------------------------------------------------------- the acts

    private RegisterView create(TenantId tenant, String name, SaveRegisterCommand command) {
        if (registers.countByRestaurantId(tenant.value()) >= REGISTER_MAX) {
            LOG.info("Register refused: the restaurant already holds the most it may");
            throw ShiftRules.registerLimitReached(REGISTER_MAX);
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Register created;
        try {
            created = registers.saveAndFlush(Register.create(tenant, name, now));
        } catch (DataIntegrityViolationException conflict) {
            // The name key settled a race two reads could not, and it also covers retired drawers, whose names
            // stay reserved.
            LOG.info("Register refused by the one-name-per-restaurant key");
            throw ShiftRules.registerNameTaken();
        }
        audit.record(AuditEvent.REGISTER_CREATED, created.getId(), created.getName(),
                AuditDetails.of(AuditEvent.REGISTER_CREATED).build(), command.clientRequestId(), null);
        LOG.info("Register created registerId={}", created.getId());
        return view(tenant, created);
    }

    private RegisterView update(TenantId tenant, String name, SaveRegisterCommand command) {
        // Locked, so a concurrent shift open cannot land between the open-shift check below and the retirement.
        Register register = registers.lockByRestaurantIdAndId(tenant.value(), command.registerId())
                .orElseThrow(ShiftRules::notFound);
        boolean active = command.active() == null || command.active();
        List<String> changed = new ArrayList<>();
        if (!register.getName().equals(name)) {
            changed.add("name");
        }
        if (register.isActive() != active) {
            changed.add("active");
        }
        if (!active && shifts.findOpenByRestaurantIdAndRegisterId(tenant.value(), register.getId()).isPresent()) {
            LOG.info("Register retirement refused: a shift is open on it registerId={}", register.getId());
            throw ShiftRules.registerHasOpenShift();
        }

        register.rename(name);
        if (active) {
            register.restore();
        } else {
            register.retire();
        }
        Register saved;
        try {
            saved = registers.saveAndFlush(register);
        } catch (DataIntegrityViolationException conflict) {
            LOG.info("Register rename refused by the one-name-per-restaurant key");
            throw ShiftRules.registerNameTaken();
        }
        audit.record(AuditEvent.REGISTER_UPDATED, saved.getId(), saved.getName(),
                AuditDetails.of(AuditEvent.REGISTER_UPDATED).names("changedFields", changed).build(),
                command.clientRequestId(), null);
        LOG.info("Register updated registerId={} active={} changedFields={}", saved.getId(), saved.isActive(),
                changed);
        return view(tenant, saved);
    }

    // -------------------------------------------------------------------------------------------- plumbing

    /** The name as the column takes it: trimmed, present, short enough and free of control characters. */
    private static String name(String name) {
        if (name == null || name.isBlank()) {
            throw ShiftRules.registerNameInvalid("Give the register a name, such as Register 2.");
        }
        String trimmed = name.strip();
        if (trimmed.length() > NAME_MAX) {
            throw ShiftRules.registerNameInvalid("Keep the register's name to 60 characters.");
        }
        if (trimmed.chars().anyMatch(Character::isISOControl)) {
            throw ShiftRules.registerNameInvalid("The register's name must not contain control characters.");
        }
        return trimmed;
    }

    private RegisterView view(TenantId tenant, Register register) {
        UUID openShiftId = shifts.findOpenByRestaurantIdAndRegisterId(tenant.value(), register.getId())
                .map(Shift::getId)
                .orElse(null);
        return new RegisterView(register.getId(), register.getName(), register.isActive(),
                register.getCreatedAt(), openShiftId);
    }

    /** A saved register, and whether this request is the one that created it. */
    record Saved(RegisterView register, boolean created) {
    }
}
