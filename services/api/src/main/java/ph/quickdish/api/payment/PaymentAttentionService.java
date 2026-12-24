package ph.quickdish.api.payment;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.ordering.HeldCartViews.HeldCartView;
import ph.quickdish.api.ordering.OrderChannel;
import ph.quickdish.api.ordering.StaffHeldCartService;
import ph.quickdish.api.payment.CashPaymentViews.CashPayment;
import ph.quickdish.api.payment.CashPaymentViews.SubjectKind;
import ph.quickdish.api.payment.PaymentAttentionViews.AttentionAction;
import ph.quickdish.api.payment.PaymentAttentionViews.AttentionOutcome;
import ph.quickdish.api.payment.PaymentAttentionViews.AttentionPage;
import ph.quickdish.api.payment.PaymentAttentionViews.AttentionReason;
import ph.quickdish.api.payment.PaymentAttentionViews.AttentionRow;

/**
 * The queue the counter works when a customer says "it did not go through", and the three safe acts it offers.
 *
 * <p>A payment needs attention when it is still {@code CREATING} or {@code PENDING} past the staleness window, or
 * when it is {@code FAILED} or {@code EXPIRED} and nothing has settled against its subject since. Both an order's
 * payment and a tab share's appear, which is why every join below is a left join: a share's payment names no
 * order, and an inner join on {@code orders} hides it completely.
 *
 * <p>The three acts are {@code COLLECT_CASH}, {@code CANCEL_UNPAID_ORDER} and {@code RECREATE_ORDER}, and each is
 * the shipped path for that act rather than a second implementation of it: taking cash goes through
 * {@link CashPaymentService}, which expires a live hosted session at the provider first; cancelling goes through
 * {@link RefundService#cancelOrder}; and recreating parks the original's lines as a held cart for the counter to
 * review and place. There is deliberately no "mark paid" and no new provider request of any kind — whether a
 * provider payment succeeded is the provider's answer, carried by its verified webhook.
 *
 * <p>Acts run <strong>outside</strong> a transaction, because the cash path may call the provider; each opens its
 * own, which is the shape {@link CashPaymentService} already uses. Only the audit row is written here, and it is
 * written after the act it records has committed, so a refused act records nothing.
 */
@Service
public class PaymentAttentionService {

    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;

    private static final Logger LOG = LoggerFactory.getLogger(PaymentAttentionService.class);

    /**
     * Every join is a left join on purpose. A share's payment carries {@code tab_share_id} and no
     * {@code order_id}, so the inner join the payments list uses hides it; the tab is joined through the share so
     * the row can name the table the diner is sitting at.
     */
    private static final String FROM = """
              from payments p
              left join orders o on o.restaurant_id = p.restaurant_id and o.id = p.order_id
              left join tab_shares s on s.restaurant_id = p.restaurant_id and s.id = p.tab_share_id
              left join tabs t on t.restaurant_id = s.restaurant_id and t.id = s.tab_id
            """;

    /**
     * The queue's own predicate. "Nothing settled against the subject" is asked of the subject rather than of this
     * row, because a diner who failed online and then paid cash leaves a FAILED row behind that needs nobody.
     */
    private static final String FILTERS = """
             where p.restaurant_id = :restaurantId
               and (
                 (p.status in ('CREATING', 'PENDING') and p.created_at < cast(:staleBefore as timestamptz))
                 or (p.status in ('FAILED', 'EXPIRED') and not exists (
                       select 1 from payments q
                        where q.restaurant_id = p.restaurant_id and q.status = 'PAID'
                          and (q.order_id = p.order_id or q.tab_share_id = p.tab_share_id)))
               )
            """;

    private static final String COLUMNS = """
            select p.id, p.status, p.amount_centavos, p.payment_method, p.created_at, p.last_failure_code,
                   p.reconciliation_code, p.order_id, p.tab_id, p.tab_share_id,
                   o.order_number, o.channel, o.status as order_status, o.version as order_version,
                   o.total_centavos + o.service_charge_centavos as order_amount_due_centavos,
                   s.label as share_label, s.status as share_status, s.amount_due_centavos as share_amount_due,
                   t.table_label
            """;

    private final JdbcClient jdbc;
    private final CashPaymentService cash;
    private final RefundService refunds;
    private final StaffHeldCartService heldCarts;
    private final AuditTrail audit;
    private final TransactionTemplate transaction;
    private final Duration staleAfter;
    private final Clock clock;

    PaymentAttentionService(JdbcClient jdbc, CashPaymentService cash, RefundService refunds,
            StaffHeldCartService heldCarts, AuditTrail audit, PlatformTransactionManager transactionManager,
            @Value("${quickdish.payment.attention.stale-after:PT2M}") Duration staleAfter, Clock clock) {
        this.jdbc = jdbc;
        this.cash = cash;
        this.refunds = refunds;
        this.heldCarts = heldCarts;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactionManager);
        this.staleAfter = staleAfter;
        this.clock = clock;
    }

    /** One page of the payments that need somebody to look at them, oldest first. */
    @PreAuthorize("hasAuthority('PERM_PAYMENT_READ')")
    @Transactional(readOnly = true)
    public AttentionPage list(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST,
                    "page must be 0 or more and size between 1 and " + MAX_PAGE_SIZE + ".");
        }
        TenantId tenant = TenantContext.requireTenantId();
        OffsetDateTime staleBefore = clock.instant().minus(staleAfter).atOffset(ZoneOffset.UTC);
        long total = jdbc.sql("select count(*)" + FROM + FILTERS)
                .param("restaurantId", tenant.value())
                .param("staleBefore", staleBefore)
                .query(Long.class)
                .single();
        List<AttentionRow> rows = jdbc.sql(COLUMNS + FROM + FILTERS
                        + " order by p.created_at, p.id limit :limit offset :offset")
                .param("restaurantId", tenant.value())
                .param("staleBefore", staleBefore)
                .param("limit", size)
                .param("offset", (long) page * size)
                .query((rs, row) -> row(Facts.read(rs)))
                .list();
        return new AttentionPage(rows, page, size, total, (int) ((total + size - 1) / size));
    }

    /**
     * Takes one of the three safe acts on one stuck payment. Must be called without a transaction: the cash path
     * closes a live hosted session at the provider before it collects anything.
     *
     * @throws ApiProblemException {@code 404} when the restaurant has no such payment, {@code 400} when the act's
     *         own required field is missing, {@code 409} for the refusals the shipped paths raise:
     *         {@code payment-already-settled}, {@code payment-in-progress}, {@code cash-not-collectable},
     *         {@code shift-not-open}, {@code order-not-cancellable}, {@code order-not-recreatable} and
     *         {@code request-key-reused}
     */
    public AttentionOutcome act(UUID paymentId, PaymentAttentionRequest request) {
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        Facts facts = facts(tenant, paymentId);
        if (facts.status() == PaymentStatus.PAID) {
            // It was paid between the screen being drawn and the act being pressed. Nothing is done to it.
            throw CashRules.alreadySettled();
        }
        AttentionOutcome outcome = switch (request.requireAction()) {
            case COLLECT_CASH -> collectCash(tenant, facts, request);
            case CANCEL_UNPAID_ORDER -> cancelUnpaidOrder(facts, request);
            case RECREATE_ORDER -> recreateOrder(tenant, facts, request);
        };
        record(tenant, facts, outcome, request.clientRequestId());
        return outcome;
    }

    // ------------------------------------------------------------------------------------------- the acts

    /** Money at the counter, through the shipped cash path, which closes any live hosted session first. */
    private AttentionOutcome collectCash(TenantId tenant, Facts facts, PaymentAttentionRequest request) {
        long tendered = request.requireTendered();
        CashTenderCommand command = new CashTenderCommand(request.clientRequestId(), tendered,
                facts.amountDueCentavos());
        CashPayment collected = facts.isShare()
                ? cash.collectForShare(facts.tabId(), facts.shareId(), command)
                : cash.collectForOrder(facts.orderId(), command);
        LOG.info("Stuck payment settled in cash subjectKind={}", facts.subjectKind());
        return new AttentionOutcome(facts.paymentId(), AttentionAction.COLLECT_CASH, status(tenant,
                facts.paymentId()), facts.orderId(), null, collected.changeCentavos());
    }

    /** The ordinary cancel of an unpaid order, which expires the provider session before it cancels anything. */
    private AttentionOutcome cancelUnpaidOrder(Facts facts, PaymentAttentionRequest request) {
        if (facts.isShare()) {
            throw CashRules.notCollectable("A share of a tab is voided from the tab, not cancelled here.");
        }
        refunds.cancelOrder(facts.orderId(), new CancelOrderCommand(request.clientRequestId(),
                facts.orderVersion(), request.requireReason(), request.note()));
        LOG.info("Unpaid order cancelled from the payments queue");
        return new AttentionOutcome(facts.paymentId(), AttentionAction.CANCEL_UNPAID_ORDER, PaymentStatus.EXPIRED,
                facts.orderId(), null, null);
    }

    /** The original's lines parked as a cart. It places nothing: the counter reviews it and places it. */
    private AttentionOutcome recreateOrder(TenantId tenant, Facts facts, PaymentAttentionRequest request) {
        if (facts.isShare()) {
            throw CashRules.notCollectable("A share of a tab is re-keyed as a round on the tab, not here.");
        }
        HeldCartView cart = heldCarts.holdFromOrder(tenant, facts.orderId(), request.clientRequestId());
        LOG.info("Order re-keyed as a held cart from the payments queue lineCount={}", cart.lineCount());
        return new AttentionOutcome(facts.paymentId(), AttentionAction.RECREATE_ORDER, facts.status(),
                facts.orderId(), cart.id(), null);
    }

    /**
     * Records the act once it has committed, in a transaction of its own. The queue's three acts need no
     * permission this product did not already have, so the row names the act and nothing about an override.
     */
    private void record(TenantId tenant, Facts facts, AttentionOutcome outcome, UUID clientRequestId) {
        transaction.executeWithoutResult(status -> audit.record(AuditEvent.PAYMENT_RECOVERY_ACTED,
                facts.paymentId(), facts.subjectLabel(),
                AuditDetails.of(AuditEvent.PAYMENT_RECOVERY_ACTED)
                        .text("action", outcome.action().name())
                        .text("paymentStatus", outcome.paymentStatus().name())
                        .text("subjectKind", facts.subjectKind().name())
                        .build(),
                clientRequestId, null));
    }

    // -------------------------------------------------------------------------------------------- reading

    /** One payment of this restaurant with its subject's own facts, or a {@code 404}. */
    private Facts facts(TenantId tenant, UUID paymentId) {
        return jdbc.sql(COLUMNS + FROM + " where p.restaurant_id = :restaurantId and p.id = :paymentId")
                .param("restaurantId", tenant.value())
                .param("paymentId", paymentId)
                .query((rs, row) -> Facts.read(rs))
                .optional()
                .orElseThrow(CashRules::notFound);
    }

    /** The stuck payment's status once the act has committed, read back rather than assumed. */
    private PaymentStatus status(TenantId tenant, UUID paymentId) {
        return jdbc.sql("select status from payments where restaurant_id = :restaurantId and id = :paymentId")
                .param("restaurantId", tenant.value())
                .param("paymentId", paymentId)
                .query(String.class)
                .optional()
                .map(PaymentStatus::valueOf)
                .orElse(PaymentStatus.EXPIRED);
    }

    private static AttentionRow row(Facts facts) {
        return new AttentionRow(facts.paymentId(), facts.reason(), facts.subjectKind(), facts.subjectId(),
                facts.subjectLabel(), facts.status(), facts.amountCentavos(), facts.method(), facts.createdAt(),
                facts.lastFailureCode(), facts.reconciliationCode(), facts.availableActions());
    }

    /**
     * One row of the queue as the database answers it: the payment, and the subject facts every gate below turns
     * on. It is an in-process value, not a response body.
     */
    private record Facts(UUID paymentId, PaymentStatus status, long amountCentavos, String method,
            Instant createdAt, String lastFailureCode, String reconciliationCode, UUID orderId, UUID tabId,
            UUID shareId, String orderNumber, OrderChannel channel, String orderStatus, long orderVersion,
            long orderAmountDueCentavos, String shareLabel, String shareStatus, long shareAmountDueCentavos,
            String tableLabel) {

        private static final String AWAITING_PAYMENT = "AWAITING_PAYMENT";

        static Facts read(java.sql.ResultSet rs) throws java.sql.SQLException {
            String channel = rs.getString("channel");
            OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
            return new Facts(rs.getObject("id", UUID.class), PaymentStatus.valueOf(rs.getString("status")),
                    rs.getLong("amount_centavos"), rs.getString("payment_method"),
                    createdAt == null ? null : createdAt.toInstant(), rs.getString("last_failure_code"),
                    rs.getString("reconciliation_code"), rs.getObject("order_id", UUID.class),
                    rs.getObject("tab_id", UUID.class), rs.getObject("tab_share_id", UUID.class),
                    rs.getString("order_number"),
                    channel == null ? null : OrderChannel.parse(channel).orElse(null),
                    rs.getString("order_status"), rs.getLong("order_version"),
                    rs.getLong("order_amount_due_centavos"), rs.getString("share_label"),
                    rs.getString("share_status"), rs.getLong("share_amount_due"), rs.getString("table_label"));
        }

        boolean isShare() {
            return shareId != null;
        }

        SubjectKind subjectKind() {
            return isShare() ? SubjectKind.TAB_SHARE : SubjectKind.ORDER;
        }

        UUID subjectId() {
            return isShare() ? shareId : orderId;
        }

        /** The order number, or the tab's table and the share's own label. Never a diner's name. */
        String subjectLabel() {
            return isShare() ? "%s, %s".formatted(tableLabel, shareLabel) : orderNumber;
        }

        long amountDueCentavos() {
            return isShare() ? shareAmountDueCentavos : orderAmountDueCentavos;
        }

        AttentionReason reason() {
            return switch (status) {
                case CREATING -> AttentionReason.STALE_CREATING;
                case PENDING -> AttentionReason.STALE_PENDING;
                case FAILED -> AttentionReason.FAILED_UNSETTLED;
                default -> AttentionReason.EXPIRED_UNSETTLED;
            };
        }

        /**
         * What this row actually allows. Cash needs a subject that can still take money; cancelling and
         * recreating are an order's acts, and recreating is a counter sale's: a diner's own order is the diner's
         * to place again, and a share is re-keyed as a round on its tab.
         */
        List<AttentionAction> availableActions() {
            List<AttentionAction> actions = new ArrayList<>();
            boolean payable = isShare()
                    ? "PLANNED".equals(shareStatus) || "PAYING".equals(shareStatus)
                    : AWAITING_PAYMENT.equals(orderStatus);
            if (payable && amountDueCentavos() > 0) {
                actions.add(AttentionAction.COLLECT_CASH);
            }
            if (!isShare() && AWAITING_PAYMENT.equals(orderStatus)) {
                actions.add(AttentionAction.CANCEL_UNPAID_ORDER);
            }
            if (!isShare() && channel != null && channel.isStaffEntered()) {
                actions.add(AttentionAction.RECREATE_ORDER);
            }
            return List.copyOf(actions);
        }
    }
}
