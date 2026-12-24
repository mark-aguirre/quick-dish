package ph.quickdish.api.offline;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The queue of cash acts a terminal performed offline, and the decision taken on each. It is the only type this
 * feature publishes to the rest of the application: the sync service claims a command by its client key, applies it
 * or rejects it with a conflict code, and the shift and Z-read gates ask how many a register still has queued.
 *
 * <p>Every method runs inside the caller's transaction, which {@link Propagation#MANDATORY} enforces: applying a
 * command and writing the cash it describes are one decision, and a command marked applied in its own transaction
 * could outlive a payment that rolled back.
 *
 * <p>{@link #claim} is what makes a resent batch safe. The command id is the terminal's own key, so a command that
 * is already {@code APPLIED} or {@code REJECTED} is answered with the decision it already received rather than
 * being decided a second time — which is the whole reason a cashier may press Sync as often as they like.
 */
@Service
public class OfflineCommandStore {

    private static final Logger LOG = LoggerFactory.getLogger(OfflineCommandStore.class);

    /** One queued act, as the rest of the application reads it. */
    public record CommandRef(UUID id, UUID registerId, OfflineCommandKind kind, long snapshotVersion,
            OfflineCommandState state, OfflineConflictCode conflictCode, String payload, Instant createdAt,
            Instant appliedAt) {

        /** Whether this command has already been decided, in which case a resent batch is replaying it. */
        public boolean decided() {
            return state != OfflineCommandState.QUEUED;
        }
    }

    private final OfflineCommandRepository commands;

    OfflineCommandStore(OfflineCommandRepository commands) {
        this.commands = commands;
    }

    /**
     * Takes the command's row for this transaction, inserting it as {@code QUEUED} the first time the terminal
     * sends it and returning the decision it already carries on every later send. The caller checks
     * {@link CommandRef#decided()} and skips a command that has been settled.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public CommandRef claim(TenantId tenant, UUID clientKey, UUID registerId, OfflineCommandKind kind,
            String payload, long snapshotVersion, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(clientKey, "clientKey");
        Objects.requireNonNull(registerId, "registerId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(payload, "payload");
        Optional<OfflineCommand> existing = commands.lockByRestaurantIdAndId(tenant.value(), clientKey);
        if (existing.isPresent()) {
            LOG.debug("Offline command replayed state={}", existing.get().getState());
            return refOf(existing.get());
        }
        return refOf(commands.saveAndFlush(
                OfflineCommand.queued(tenant, clientKey, registerId, kind, payload, snapshotVersion, now)));
    }

    /**
     * Marks a claimed command applied, in the same transaction as the cash it wrote.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such command
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public CommandRef markApplied(TenantId tenant, UUID clientKey, Instant now) {
        OfflineCommand command = locked(tenant, clientKey);
        command.apply(now);
        LOG.info("Offline command applied kind={}", command.getKind());
        return refOf(commands.saveAndFlush(command));
    }

    /**
     * Marks a claimed command refused, with the stable code that says why. The refusal commits while whatever the
     * command would have written does not, which is why the two are separate statements.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such command
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public CommandRef markRejected(TenantId tenant, UUID clientKey, OfflineConflictCode conflictCode) {
        Objects.requireNonNull(conflictCode, "conflictCode");
        OfflineCommand command = locked(tenant, clientKey);
        command.reject(conflictCode);
        LOG.info("Offline command refused kind={} conflictCode={}", command.getKind(), conflictCode);
        return refOf(commands.saveAndFlush(command));
    }

    /**
     * How many acts this register has still to replay. It is the count the console shell shows and the gate that
     * holds a shift close and a Z-read: a drawer cannot be counted while money it took has not been written down.
     */
    @Transactional(readOnly = true)
    public long unsyncedFor(TenantId tenant, UUID registerId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(registerId, "registerId");
        return commands.countByRestaurantIdAndRegisterIdAndState(tenant.value(), registerId,
                OfflineCommandState.QUEUED);
    }

    /**
     * How many acts this restaurant has still to replay, across every register. It is the gate the Z-read asks:
     * one day's figures cannot be filed while any drawer has money it took that nobody has written down.
     */
    @Transactional(readOnly = true)
    public long unsyncedFor(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        return commands.countByRestaurantIdAndState(tenant.value(), OfflineCommandState.QUEUED);
    }

    /** One page of what this restaurant's sync refused, newest first. */
    @Transactional(readOnly = true)
    public List<CommandRef> conflicts(TenantId tenant, int page, int size) {
        Objects.requireNonNull(tenant, "tenant");
        return commands.findByRestaurantIdAndStateOrderByCreatedAtDesc(tenant.value(),
                        OfflineCommandState.REJECTED, PageRequest.of(page, size)).stream()
                .map(OfflineCommandStore::refOf)
                .toList();
    }

    /** How many refusals this restaurant has in total, for the page count. */
    @Transactional(readOnly = true)
    public long conflictCount(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        return commands.countByRestaurantIdAndState(tenant.value(), OfflineCommandState.REJECTED);
    }

    /** One command of this restaurant, or empty. */
    @Transactional(readOnly = true)
    public Optional<CommandRef> find(TenantId tenant, UUID clientKey) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(clientKey, "clientKey");
        return commands.findByRestaurantIdAndId(tenant.value(), clientKey).map(OfflineCommandStore::refOf);
    }

    private OfflineCommand locked(TenantId tenant, UUID clientKey) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(clientKey, "clientKey");
        return commands.lockByRestaurantIdAndId(tenant.value(), clientKey)
                .orElseThrow(OfflineRules::notFound);
    }

    private static CommandRef refOf(OfflineCommand command) {
        return new CommandRef(command.getId(), command.getRegisterId(), command.getKind(),
                command.getSnapshotVersion(), command.getState(), command.getConflictCode(),
                command.getPayload(), command.getCreatedAt(), command.getAppliedAt());
    }
}
