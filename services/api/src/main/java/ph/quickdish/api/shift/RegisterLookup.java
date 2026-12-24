package ph.quickdish.api.shift;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Which drawer a write belongs to. It is the register half of what {@link OpenShiftLookup} does for shifts: the
 * caller names a register, this resolves it, proves it is live and holds its row lock for the rest of the caller's
 * transaction, so a retirement cannot land between the check and the write that depends on it.
 *
 * <p>{@link #resolveDefault} exists because the product had one unnamed drawer per restaurant before registers
 * existed, and every caller written against that still asks for "the restaurant's drawer". It answers with the
 * tenant's single live register, and creates {@code Main register} when the tenant has none at all — which is the
 * same row {@code V41} inserted for every restaurant that existed when registers were introduced, written for one
 * that was created afterwards. It is deliberately a get-or-create and not a read: a restaurant with no drawer
 * cannot open a shift, and refusing the first sale of a new restaurant to protect a lookup's purity would be the
 * wrong trade.
 */
@Service
public class RegisterLookup {

    private static final Logger LOG = LoggerFactory.getLogger(RegisterLookup.class);

    /** A register as the rest of the application names it: an id and the name a document prints. */
    public record RegisterRef(UUID id, String name) {

        public RegisterRef {
            Objects.requireNonNull(id, "id");
        }
    }

    private final RegisterRepository registers;
    private final Clock clock;

    RegisterLookup(RegisterRepository registers, Clock clock) {
        this.registers = registers;
        this.clock = clock;
    }

    /**
     * The named register, locked for the rest of the caller's transaction.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such register,
     *         {@code 409 register-not-active} when it has been retired
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public RegisterRef requireActive(TenantId tenant, UUID registerId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(registerId, "registerId");
        Register register = registers.lockByRestaurantIdAndId(tenant.value(), registerId)
                .orElseThrow(ShiftRules::notFound);
        if (!register.isActive()) {
            LOG.info("Register refused: it has been retired");
            throw ShiftRules.registerNotActive();
        }
        return new RegisterRef(register.getId(), register.getName());
    }

    /**
     * The tenant's single live register, created if it has none, locked for the rest of the caller's transaction.
     * Callers that name a register use {@link #requireActive} instead; this is for the paths written before a
     * drawer had a name.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public RegisterRef resolveDefault(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        List<Register> active = registers.findByRestaurantIdAndActiveOrderByNameAsc(tenant.value(), true);
        if (active.isEmpty()) {
            Register created = registers.saveAndFlush(Register.create(tenant, Register.DEFAULT_NAME,
                    clock.instant().truncatedTo(ChronoUnit.MICROS)));
            LOG.info("Register created for a restaurant that had none name={}", created.getName());
            return requireActive(tenant, created.getId());
        }
        // The first by name, which on the one-drawer restaurant this resolution exists for is the only one.
        return requireActive(tenant, active.getFirst().getId());
    }

    /** One register of this restaurant, or empty. A read: it takes no lock and writes nothing. */
    @Transactional(readOnly = true)
    public Optional<RegisterRef> find(TenantId tenant, UUID registerId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(registerId, "registerId");
        return registers.findByRestaurantIdAndId(tenant.value(), registerId)
                .map(register -> new RegisterRef(register.getId(), register.getName()));
    }
}
