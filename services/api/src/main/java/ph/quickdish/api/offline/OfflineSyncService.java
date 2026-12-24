package ph.quickdish.api.offline;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.offline.CatalogSnapshotService.SnapshotStatus;
import ph.quickdish.api.offline.OfflineCommandStore.CommandRef;
import ph.quickdish.api.offline.OfflineViews.OfflineCommandResultView;
import ph.quickdish.api.offline.OfflineViews.OfflineSyncResultView;
import ph.quickdish.api.ordering.CheckoutRequest.BundleRequest;
import ph.quickdish.api.ordering.CheckoutRequest.ItemRequest;
import ph.quickdish.api.ordering.HoldCartRequest;
import ph.quickdish.api.ordering.OrderChannel;
import ph.quickdish.api.ordering.StaffHeldCartService;
import ph.quickdish.api.payment.CashPaymentService;
import ph.quickdish.api.payment.CashTenderCommand;
import ph.quickdish.api.receipt.ReceiptService;
import ph.quickdish.api.shift.CashMovementKind;
import ph.quickdish.api.shift.CashMovementReason;
import ph.quickdish.api.shift.RegisterLookup;
import ph.quickdish.api.shift.ShiftService;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Replays the cash acts one terminal performed while it could not reach the API, applying each exactly once.
 *
 * <p><strong>Why no provider payment can be queued.</strong> The four kinds are cash only, by database CHECK as
 * well as by this dispatch: take cash for an order, take cash for a share, move cash into or out of the drawer,
 * park a cart. There is no shape in which a card or e-wallet payment could be queued, so "no online payment while
 * offline" is not a screen rule that a stale tab could slip past — whether a provider payment succeeded is the
 * provider's answer, and the provider cannot be reached without a network.
 *
 * <p><strong>How exactly once holds.</strong> The command's id is the terminal's own key, generated when the
 * cashier confirmed the act and kept through every retry. It is the primary key of {@code offline_commands}, and
 * it is also the {@code clientRequestId} this service hands to whichever service does the work — every one of
 * which already reads its request key first and replays rather than repeating. So a batch resent after a crash
 * between the write and the bookkeeping applies nothing new: the payment path answers with the tender it already
 * took, and the command is marked applied on the second pass instead of the first.
 *
 * <p>It runs <strong>outside</strong> a transaction, because {@link CashPaymentService} must be called without
 * one, and opens its own around the claim and the decision. One act that cannot be applied never holds up the
 * rest: each is answered individually with {@code APPLIED}, {@code REJECTED} and a stable conflict code, or left
 * {@code QUEUED} when the server cannot settle it alone — a drawer movement a cashier needs a manager's grant for
 * stays queued, and keeps holding the shift close, until a manager syncs it.
 */
@Service
public class OfflineSyncService {

    private static final Logger LOG = LoggerFactory.getLogger(OfflineSyncService.class);
    /**
     * Unknown fields in a payload are dropped rather than refused: the payload is the terminal's own record of an
     * act, and a console a version ahead must not make a night of sales unsyncable.
     */
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private static final int PAGE_SIZE_MAX = 100;
    private static final int PAGE_SIZE_DEFAULT = 20;

    /**
     * One queued act as the terminal sends it.
     *
     * @param id the terminal's own key for the act, which is what makes applying it twice impossible
     * @param payload what the act asked for, as the terminal recorded it. Every figure in it is a claim: the
     *        server re-prices and re-checks before it writes anything
     * @param occurredAt when the cashier confirmed it, by the terminal's clock. It is recorded as stated and
     *        decides no business date, receipt number or shift — those are the server's
     */
    public record CommandSubmission(UUID id, OfflineCommandKind kind, long snapshotVersion,
            Map<String, Object> payload, Instant occurredAt) {
    }

    /** A batch of queued acts for one register, all priced against one catalog. */
    public record SyncCommand(UUID clientRequestId, UUID registerId, long snapshotVersion,
            List<CommandSubmission> commands) {
    }

    private final OfflineCommandStore commands;
    private final CatalogSnapshotService snapshots;
    private final RegisterLookup registers;
    private final CashPaymentService cash;
    private final ShiftService shifts;
    private final StaffHeldCartService heldCarts;
    private final StatutoryDiscountService discounts;
    private final ReceiptService receipts;
    private final OfflineProperties properties;
    private final AuditTrail audit;
    private final TransactionTemplate transaction;
    private final Clock clock;

    OfflineSyncService(OfflineCommandStore commands, CatalogSnapshotService snapshots, RegisterLookup registers,
            CashPaymentService cash, ShiftService shifts, StaffHeldCartService heldCarts,
            StatutoryDiscountService discounts, ReceiptService receipts, OfflineProperties properties,
            AuditTrail audit, PlatformTransactionManager transactionManager, Clock clock) {
        this.commands = commands;
        this.snapshots = snapshots;
        this.registers = registers;
        this.cash = cash;
        this.shifts = shifts;
        this.heldCarts = heldCarts;
        this.discounts = discounts;
        this.receipts = receipts;
        this.properties = properties;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /**
     * Replays one batch. Must be called without a transaction.
     *
     * @throws ApiProblemException {@code 404} for a register this restaurant does not have;
     *         {@code 409 register-not-active} for a retired one; {@code 409 snapshot-unknown} or
     *         {@code snapshot-retired} for a catalog this server did not issue or has replaced;
     *         {@code 409 offline-batch-too-large} for a batch above the cap; {@code 400} for a payload that cannot
     *         mean anything
     */
    @PreAuthorize("hasAuthority('PERM_OFFLINE_OPERATE')")
    public OfflineSyncResultView sync(SyncCommand command) {
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        List<CommandSubmission> batch = command.commands() == null ? List.of() : command.commands();
        if (batch.isEmpty()) {
            throw OfflineRules.commandInvalid("Send at least one queued act to sync.");
        }
        if (batch.size() > properties.maxBatchSize()) {
            throw OfflineRules.batchTooLarge();
        }
        // The drawer the acts belong to, which must still be one this restaurant trades on. A retired register is
        // refused here rather than by the foreign key, so the answer says what is wrong.
        //
        // It is read in a transaction of its own rather than in this method's, because this method deliberately
        // has none: every command below is claimed and applied in its own, which is what keeps one act's refusal
        // from rolling back the acts beside it and what makes a resent batch idempotent per act. The lookup it
        // calls is MANDATORY on purpose — a register may not be resolved outside a transaction — so the boundary
        // belongs here, around the pre-flight, and never around the replay loop.
        RegisterLookup.RegisterRef register = Objects.requireNonNull(
                transaction.execute(status -> registers.requireActive(tenant, command.registerId())), "register");
        requireIssuedSnapshot(tenant, command.snapshotVersion());
        // A command may name an older version than the batch — a terminal that loaded the catalog mid-outage —
        // but never one this server has no row for: there would be nothing for the command's own row to point at.
        batch.stream()
                .map(CommandSubmission::snapshotVersion)
                .filter(version -> version != command.snapshotVersion())
                .distinct()
                .forEach(version -> {
                    if (snapshots.statusOf(tenant, version) == SnapshotStatus.UNKNOWN) {
                        throw OfflineRules.snapshotUnknown();
                    }
                });

        List<OfflineCommandResultView> results = new ArrayList<>(batch.size());
        int applied = 0;
        int rejected = 0;
        for (CommandSubmission submission : batch) {
            OfflineCommandResultView result = replay(tenant, register.id(), submission);
            results.add(result);
            if (result.state() == OfflineCommandState.APPLIED) {
                applied++;
            } else if (result.state() == OfflineCommandState.REJECTED) {
                rejected++;
            }
        }
        long unsynced = commands.unsyncedFor(tenant, register.id());
        LOG.info("Offline batch synced appliedCount={} rejectedCount={} unsyncedCount={}", applied, rejected,
                unsynced);
        return new OfflineSyncResultView(applied, rejected, List.copyOf(results), unsynced);
    }

    /**
     * One page of what this restaurant's syncs refused, newest first, each with the code that explains it and a
     * short description of the act it was. A refused act took no money and wrote nothing; the manager decides what
     * to do about the sale it describes.
     */
    @PreAuthorize("hasAuthority('PERM_OFFLINE_RESOLVE')")
    public OfflineViews.OfflineConflictPageView conflicts(Integer page, Integer size) {
        TenantId tenant = TenantContext.requireTenantId();
        int pageNumber = page == null || page < 0 ? 0 : page;
        int pageSize = size == null || size < 1 ? PAGE_SIZE_DEFAULT : Math.min(size, PAGE_SIZE_MAX);
        List<OfflineViews.OfflineConflictView> items = commands.conflicts(tenant, pageNumber, pageSize).stream()
                .map(command -> conflictView(tenant, command))
                .toList();
        long total = commands.conflictCount(tenant);
        return new OfflineViews.OfflineConflictPageView(items, pageNumber, pageSize, total,
                (int) Math.ceilDiv(total, (long) pageSize));
    }

    private OfflineViews.OfflineConflictView conflictView(TenantId tenant, CommandRef command) {
        StoredPayload stored = readStored(command.payload());
        String registerName = registers.find(tenant, command.registerId())
                .map(RegisterLookup.RegisterRef::name)
                .orElse("Register");
        return new OfflineViews.OfflineConflictView(command.id(), command.registerId(), registerName,
                command.kind(), command.conflictCode(), stored.occurredAt(command.createdAt()),
                command.createdAt(), summary(command.kind(), stored));
    }

    /**
     * What the act was for, in one sentence written from the figures the terminal recorded. It names no customer
     * and states nothing as an accepted amount: a refused act took no money.
     */
    private static String summary(OfflineCommandKind kind, StoredPayload stored) {
        Map<String, Object> payload = stored.payload();
        return switch (kind) {
            case COLLECT_ORDER_CASH, COLLECT_SHARE_CASH -> label(kind) + ": the till recorded "
                    + pesos(number(payload, "tenderedCentavos")) + " tendered against "
                    + pesos(number(payload, "expectedAmountDueCentavos")) + " due.";
            case RECORD_DRAWER_MOVEMENT -> "Drawer movement: " + text(payload, "kind") + " of "
                    + pesos(number(payload, "amountCentavos")) + " for " + text(payload, "reasonCode") + ".";
            case HOLD_CART -> "Held cart with " + lineCount(payload) + " line(s), priced against the stored menu.";
        };
    }

    private static long number(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        return value instanceof Number figure ? figure.longValue() : 0L;
    }

    private static String text(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        return value == null ? "an unstated reason" : String.valueOf(value);
    }

    private static int lineCount(Map<String, Object> payload) {
        Object items = payload.get("items");
        return items instanceof List<?> lines ? lines.size() : 0;
    }

    /** Whole PHP centavos written the way every amount in this product is written, and never as a float. */
    private static String pesos(long centavos) {
        return "PHP %d.%02d".formatted(centavos / 100, Math.abs(centavos % 100));
    }

    // ------------------------------------------------------------------------------------- one command

    /** Claims one act, applies it if it has never been decided, and records what happened to it. */
    private OfflineCommandResultView replay(TenantId tenant, UUID registerId, CommandSubmission submission) {
        UUID id = requireId(submission);
        String stored = storedPayload(submission);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        CommandRef claimed = Objects.requireNonNull(transaction.execute(status -> commands.claim(tenant, id,
                registerId, submission.kind(), stored, submission.snapshotVersion(), now)), "claimed");
        if (claimed.decided()) {
            // The terminal is resending a batch this server already answered. Nothing is applied a second time.
            LOG.debug("Offline command replayed state={}", claimed.state());
            return resultOf(claimed);
        }
        if (snapshots.statusOf(tenant, submission.snapshotVersion()) == SnapshotStatus.RETIRED) {
            return reject(tenant, claimed, OfflineConflictCode.SNAPSHOT_RETIRED);
        }
        Optional<OfflineConflictCode> blocked = blockedBy(tenant, submission);
        if (blocked.isPresent()) {
            return reject(tenant, claimed, blocked.get());
        }
        try {
            apply(tenant, id, submission);
        } catch (ApiProblemException refusal) {
            Optional<OfflineConflictCode> code = OfflineConflict.codeFor(refusal);
            if (code.isEmpty()) {
                // Not a refusal this server can settle on its own — a drawer movement that needs a manager's
                // grant is the case this exists for. The act stays queued, keeps holding the shift close, and is
                // applied when somebody who may authorise it syncs.
                LOG.info("Offline command left queued problemCode={}", refusal.problemCode());
                return resultOf(claimed);
            }
            return reject(tenant, claimed, code.get());
        }
        return markApplied(tenant, claimed, submission);
    }

    /**
     * The two refusals the delegate would state in prose rather than in a code of its own, checked before the act
     * is applied so the conflict screen can name them: a receipt already handed over for that bill, and a
     * statutory claim still waiting for somebody to see the ID card.
     */
    private Optional<OfflineConflictCode> blockedBy(TenantId tenant, CommandSubmission submission) {
        switch (submission.kind()) {
            case COLLECT_ORDER_CASH -> {
                UUID orderId = requireSubject(orderPayload(submission).orderId(), "orderId");
                if (receipts.issuedOrderReceiptNumber(tenant, orderId).isPresent()) {
                    return Optional.of(OfflineConflictCode.RECEIPT_ALREADY_ISSUED);
                }
                if (claimPending(discounts.findForOrder(tenant, orderId)
                        .map(StatutoryDiscountService.ClaimView::status))) {
                    return Optional.of(OfflineConflictCode.CLAIM_NEEDS_VERIFICATION);
                }
            }
            case COLLECT_SHARE_CASH -> {
                UUID shareId = requireSubject(sharePayload(submission).shareId(), "shareId");
                if (receipts.issuedShareReceiptNumber(tenant, shareId).isPresent()) {
                    return Optional.of(OfflineConflictCode.RECEIPT_ALREADY_ISSUED);
                }
                if (claimPending(discounts.findForShare(tenant, shareId)
                        .map(StatutoryDiscountService.ClaimView::status))) {
                    return Optional.of(OfflineConflictCode.CLAIM_NEEDS_VERIFICATION);
                }
            }
            case RECORD_DRAWER_MOVEMENT, HOLD_CART -> {
                // A drawer movement names no bill, and a parked cart charges nobody.
            }
        }
        return Optional.empty();
    }

    private static boolean claimPending(Optional<StatutoryClaimStatus> status) {
        return status.filter(StatutoryClaimStatus.PENDING::equals).isPresent();
    }

    /**
     * Performs the act through the service that owns it, with the command's id as the request key. Every one of
     * them is already idempotent on that key, which is what makes a retried batch safe.
     */
    private void apply(TenantId tenant, UUID id, CommandSubmission submission) {
        switch (submission.kind()) {
            case COLLECT_ORDER_CASH -> {
                OrderCashPayload payload = orderPayload(submission);
                cash.collectForOrder(requireSubject(payload.orderId(), "orderId"),
                        new CashTenderCommand(id, amount(payload.tenderedCentavos(), "tenderedCentavos"),
                                amount(payload.expectedAmountDueCentavos(), "expectedAmountDueCentavos"),
                                payload.amountCentavos()));
            }
            case COLLECT_SHARE_CASH -> {
                ShareCashPayload payload = sharePayload(submission);
                cash.collectForShare(requireSubject(payload.tabId(), "tabId"),
                        requireSubject(payload.shareId(), "shareId"),
                        new CashTenderCommand(id, amount(payload.tenderedCentavos(), "tenderedCentavos"),
                                amount(payload.expectedAmountDueCentavos(), "expectedAmountDueCentavos"),
                                payload.amountCentavos()));
            }
            case RECORD_DRAWER_MOVEMENT -> {
                DrawerMovementPayload payload = payload(submission, DrawerMovementPayload.class);
                shifts.recordQueuedMovement(requireSubject(payload.shiftId(), "shiftId"), id, payload.kind(),
                        amount(payload.amountCentavos(), "amountCentavos"), payload.reasonCode(), payload.note(),
                        payload.managerOverrideToken());
            }
            case HOLD_CART -> {
                HoldCartPayload payload = payload(submission, HoldCartPayload.class);
                heldCarts.hold(new HoldCartRequest(id, payload.label(), payload.channel(), payload.tableId(),
                        payload.items(), payload.bundles(), payload.promoCode(), payload.statutoryClaimId()));
            }
        }
        LOG.info("Offline command applied kind={} tenant={}", submission.kind(), tenant.value());
    }

    // ---------------------------------------------------------------------------------------- recording

    private OfflineCommandResultView markApplied(TenantId tenant, CommandRef claimed,
            CommandSubmission submission) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        CommandRef settled = Objects.requireNonNull(transaction.execute(status -> {
            CommandRef marked = commands.markApplied(tenant, claimed.id(), now);
            audit.record(AuditEvent.OFFLINE_COMMAND_APPLIED, claimed.id(), label(submission.kind()),
                    AuditDetails.of(AuditEvent.OFFLINE_COMMAND_APPLIED)
                            .text("kind", submission.kind().name())
                            .number("snapshotVersion", submission.snapshotVersion())
                            .build(),
                    claimed.id(), null);
            return marked;
        }), "settled");
        return resultOf(settled);
    }

    /**
     * Records the refusal with its code. The command keeps its payload, so a manager can see what the act was for;
     * it never silently becomes a sale, and nothing of it was written.
     */
    private OfflineCommandResultView reject(TenantId tenant, CommandRef claimed, OfflineConflictCode code) {
        CommandRef settled = Objects.requireNonNull(transaction.execute(status -> {
            CommandRef marked = commands.markRejected(tenant, claimed.id(), code);
            audit.record(AuditEvent.OFFLINE_COMMAND_REJECTED, claimed.id(), label(claimed.kind()),
                    AuditDetails.of(AuditEvent.OFFLINE_COMMAND_REJECTED)
                            .text("kind", claimed.kind().name())
                            .text("conflictCode", code.name())
                            .number("snapshotVersion", claimed.snapshotVersion())
                            .build(),
                    claimed.id(), null);
            return marked;
        }), "settled");
        LOG.info("Offline command refused kind={} conflictCode={}", claimed.kind(), code);
        return resultOf(settled);
    }

    private static OfflineCommandResultView resultOf(CommandRef command) {
        return new OfflineCommandResultView(command.id(), command.state(), command.conflictCode(),
                command.appliedAt());
    }

    /** What the audit trail calls one act, in the words a manager reads rather than the enum's. */
    static String label(OfflineCommandKind kind) {
        return switch (kind) {
            case COLLECT_ORDER_CASH -> "Cash for an order";
            case COLLECT_SHARE_CASH -> "Cash for a share";
            case RECORD_DRAWER_MOVEMENT -> "Drawer movement";
            case HOLD_CART -> "Held cart";
        };
    }

    // ----------------------------------------------------------------------------------------- plumbing

    private void requireIssuedSnapshot(TenantId tenant, long version) {
        switch (snapshots.statusOf(tenant, version)) {
            case LIVE -> {
                // The terminal is trading on the catalog this server stands behind.
            }
            case RETIRED -> throw OfflineRules.snapshotRetired();
            case UNKNOWN -> throw OfflineRules.snapshotUnknown();
        }
    }

    /**
     * What is stored for one act: the payload exactly as the terminal recorded it, under its own key, beside the
     * moment the terminal says the cashier confirmed it. Keeping them apart is deliberate — a payload field named
     * {@code occurredAt} must not be mistaken for the terminal's clock, and neither figure is ever read as a
     * business date, a receipt number or a shift.
     */
    private static String storedPayload(CommandSubmission submission) {
        Map<String, Object> payload = submission.payload() == null ? Map.of() : submission.payload();
        Instant occurredAt = submission.occurredAt();
        return JSON.writeValueAsString(Map.of("occurredAt",
                occurredAt == null ? "" : occurredAt.toString(), "payload", payload));
    }

    /**
     * What was stored for one act, read back: the terminal's own payload and the moment it says the cashier
     * confirmed the act. A row written by a version this one cannot read answers as an empty payload rather than
     * failing the page a manager is trying to review.
     */
    private record StoredPayload(Instant statedAt, Map<String, Object> payload) {

        Instant occurredAt(Instant recordedAt) {
            return statedAt == null ? recordedAt : statedAt;
        }
    }

    private static StoredPayload readStored(String stored) {
        try {
            StoredShape shape = JSON.readValue(stored, StoredShape.class);
            Instant statedAt = shape.occurredAt() == null || shape.occurredAt().isBlank()
                    ? null
                    : Instant.parse(shape.occurredAt());
            return new StoredPayload(statedAt, shape.payload() == null ? Map.of() : shape.payload());
        } catch (RuntimeException unreadable) {
            LOG.info("A stored offline payload could not be read back");
            return new StoredPayload(null, Map.of());
        }
    }

    /** The two keys {@link #storedPayload} writes. */
    record StoredShape(String occurredAt, Map<String, Object> payload) {
    }

    private static UUID requireId(CommandSubmission submission) {
        if (submission == null || submission.id() == null || submission.kind() == null) {
            throw OfflineRules.commandInvalid("Every queued act needs an id and a kind.");
        }
        if (submission.snapshotVersion() < 1) {
            throw OfflineRules.commandInvalid("Every queued act names the catalog version it was priced against.");
        }
        return submission.id();
    }

    private static OrderCashPayload orderPayload(CommandSubmission submission) {
        return payload(submission, OrderCashPayload.class);
    }

    private static ShareCashPayload sharePayload(CommandSubmission submission) {
        return payload(submission, ShareCashPayload.class);
    }

    /** The payload read as the shape its kind means. One that cannot mean anything is a {@code 400}. */
    private static <T> T payload(CommandSubmission submission, Class<T> shape) {
        try {
            return JSON.convertValue(submission.payload() == null ? Map.of() : submission.payload(), shape);
        } catch (RuntimeException invalid) {
            LOG.info("Offline command refused: its payload is not a {}", submission.kind());
            throw OfflineRules.commandInvalid("A queued act carries a payload this kind cannot mean.");
        }
    }

    private static UUID requireSubject(UUID id, String field) {
        if (id == null) {
            throw OfflineRules.commandInvalid(field + " is required for this kind of queued act.");
        }
        return id;
    }

    private static long amount(Long centavos, String field) {
        if (centavos == null) {
            throw OfflineRules.commandInvalid(field + " is required for this kind of queued act.");
        }
        return centavos;
    }

    /** Cash taken for one order, as the terminal recorded it. */
    record OrderCashPayload(UUID orderId, Long tenderedCentavos, Long expectedAmountDueCentavos,
            Long amountCentavos) {
    }

    /** Cash taken for one share of a tab. */
    record ShareCashPayload(UUID tabId, UUID shareId, Long tenderedCentavos, Long expectedAmountDueCentavos,
            Long amountCentavos) {
    }

    /** Money moved into or out of the drawer, with the grant a cashier needed for it if one was given. */
    record DrawerMovementPayload(UUID shiftId, CashMovementKind kind, Long amountCentavos,
            CashMovementReason reasonCode, String note, String managerOverrideToken) {
    }

    /** A cart parked while the network was down, which is re-priced against the live catalog when it is placed. */
    record HoldCartPayload(String label, OrderChannel channel, UUID tableId, List<ItemRequest> items,
            List<BundleRequest> bundles, String promoCode, UUID statutoryClaimId) {
    }
}
