package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.payment.RefundItFixtures.Line;
import ph.quickdish.api.payment.RefundItFixtures.SeededOrder;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The ledger's own guarantees, proved against the database with the service bypassed: the refund trail is
 * append-only, money and provenance cannot be rewritten, a status only moves forward, the payment's two counters
 * cannot disagree with the refunds behind them, an over-refund is refused even by hand, and one caller key names
 * at most one act of a restaurant.
 *
 * <p>Every statement here is written straight through {@link JdbcTemplate}, because a guard that only holds when
 * the service writes is not a guard.
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class RefundLedgerIT {

    private static final Instant PAID_AT = Instant.now().minus(Duration.ofHours(1));

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;

    private UUID casa;
    private UUID casaTable;
    private UUID actor;
    private SeededOrder order;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        casa = RefundItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        casaTable = RefundItFixtures.table(jdbc, casa, "Table 7");
        StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
        actor = jdbc.queryForObject("select id from staff_users where restaurant_id = ? limit 1", UUID.class, casa);
        order = RefundItFixtures.paidOrder(jdbc, casa, casaTable, 1, PAID_AT,
                List.of(new Line("Adobo", 2, 40_000), new Line("Soft drink", 1, 5_000)));
    }

    // ------------------------------------------------------------------------------------- the guard trigger

    @Test
    void whatARefundRecordsCannotChange() {
        UUID refundId = insertRefund(20_000, "SUCCEEDED");

        for (String change : List.of(
                "amount_centavos = 1", "gross_centavos = 1", "merchant_discount_centavos = 1",
                "vat_exempt_centavos = 1", "statutory_discount_centavos = 1", "currency = 'USD'",
                "reason_code = 'OTHER'", "kind = 'FULL'", "provider = 'PAYMONGO'", "environment = 'LIVE'",
                "provider_reason = 'duplicate'", "client_request_id = gen_random_uuid()",
                "requested_at = now()")) {
            assertThatThrownBy(() -> jdbc.update("update order_refunds set " + change + " where id = ?", refundId))
                    .as("%s", change)
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("cannot change");
        }
    }

    @Test
    void theActorAndTheOrderARefundNamesCannotBeRewritten() {
        UUID refundId = insertRefund(20_000, "SUCCEEDED");
        UUID otherActor = UUID.randomUUID();
        jdbc.update("""
                insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status)
                values (?, ?, ?, 'Other Staff', 'test-hash', '{ADMIN}'::text[], 'ACTIVE')
                """, otherActor, casa, "other-" + otherActor + "@test.invalid");

        assertThatThrownBy(() -> jdbc.update("update order_refunds set actor_id = ? where id = ?", otherActor,
                refundId)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update order_refunds set order_id = gen_random_uuid() where id = ?",
                refundId)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aRefundCannotBeDeletedAtAll() {
        UUID refundId = insertRefund(20_000, "SUCCEEDED");

        assertThatThrownBy(() -> jdbc.update("delete from order_refunds where id = ?", refundId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("permanent record");
        assertThat(statusOf(refundId)).isEqualTo("SUCCEEDED");
    }

    @Test
    void aStatusOnlyEverMovesForward() {
        UUID requested = insertRefund(20_000, "REQUESTED");
        // Forward is allowed, one step at a time.
        settle(requested, "PENDING", null);
        settle(requested, "SUCCEEDED", Instant.now());

        // And backwards is not, from either terminal state.
        for (String backwards : List.of("REQUESTED", "PENDING")) {
            assertThatThrownBy(() -> jdbc.update(
                    "update order_refunds set status = ?, settled_at = null where id = ?", backwards, requested))
                    .as("SUCCEEDED -> %s", backwards)
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("cannot move from");
        }
        UUID failed = insertRefund(5_000, "REQUESTED");
        settle(failed, "FAILED", Instant.now());
        assertThatThrownBy(() -> jdbc.update("update order_refunds set status = 'SUCCEEDED' where id = ?", failed))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aClaimLinkCanBeStoredAtAllAndAnUnsafeOneCannot() {
        // The constraint's own regex has to be a regex Postgres accepts: an unevaluable one refuses every claim
        // link, which would mean the one rail that makes the diner collect the money could never record it.
        UUID refundId = insertRefund(20_000, "PENDING");

        // A claim link only exists alongside the provider's own id, which the ledger also requires.
        jdbc.update("update order_refunds set provider_refund_id = ?, provider_transfer_link = ? where id = ?",
                "ref_ClaimLink0000001", "https://transfer.example.test/claim/abc-123?token=x%20y#frag", refundId);

        assertThat(jdbc.queryForObject("select provider_transfer_link from order_refunds where id = ?",
                String.class, refundId)).startsWith("https://transfer.example.test/claim/");
        for (String unsafe : List.of("http://transfer.example.test/claim", "https://a b.test/claim",
                "transfer.example.test/claim", "https://x")) {
            UUID another = insertRefund(100, "PENDING");
            // Both in one statement, so the only rule left to break is the one about the link itself.
            assertThatThrownBy(() -> jdbc.update(
                    "update order_refunds set provider_refund_id = ?, provider_transfer_link = ? where id = ?",
                    "ref_Unsafe" + another.toString().replace("-", "").substring(0, 10), unsafe, another))
                    .as("%s", unsafe)
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("order_refunds_transfer_link_is_https");
        }
    }

    @Test
    void aProviderRefundIdAndAClaimLinkAreEachWrittenOnce() {
        UUID refundId = insertRefund(20_000, "REQUESTED");
        jdbc.update("""
                update order_refunds set provider_refund_id = 'ref_FirstAnswer000001',
                       provider_transfer_link = 'https://transfer.example.test/first'
                 where id = ?
                """, refundId);

        assertThatThrownBy(() -> jdbc.update(
                "update order_refunds set provider_refund_id = 'ref_SecondAnswer00001' where id = ?", refundId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("provider refund id cannot change");
        assertThatThrownBy(() -> jdbc.update(
                "update order_refunds set provider_transfer_link = 'https://transfer.example.test/second' "
                        + "where id = ?", refundId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("claim link cannot change");
    }

    @Test
    void aRefundLineAndAStaffActionCannotBeTouchedOnceWritten() {
        UUID refundId = insertRefund(20_000, "SUCCEEDED");
        UUID lineId = UUID.randomUUID();
        jdbc.update("""
                insert into order_refund_lines (id, restaurant_id, order_id, refund_id, order_item_id, quantity,
                                                gross_centavos, amount_centavos, created_at)
                values (?, ?, ?, ?, ?, 1, 20000, 20000, now())
                """, lineId, casa, order.orderId(), refundId, order.line(0));
        UUID actionId = insertAction(refundId, "REFUND_LINES", UUID.randomUUID());

        assertThatThrownBy(() -> jdbc.update("update order_refund_lines set quantity = 2 where id = ?", lineId))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("immutable");
        assertThatThrownBy(() -> jdbc.update("delete from order_refund_lines where id = ?", lineId))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("immutable");
        assertThatThrownBy(() -> jdbc.update("update order_staff_actions set note = 'changed' where id = ?",
                actionId)).isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("delete from order_staff_actions where id = ?", actionId))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("append-only");
    }

    // ------------------------------------------------------------------------ the deferred counter triggers

    @Test
    void aRefundWhoseCountersDisagreeWithItRollsTheTransactionBack() {
        // The refund row alone, with the payment's counters left where they were.
        assertThatThrownBy(() -> jdbc.update(insertRefundSql(), UUID.randomUUID(), casa, order.orderId(),
                order.paymentId(), order.snapshotId(), "FULL", "SUCCEEDED", 20_000L, 20_000L, 0L, 0L, 0L,
                "WRONG_ORDER", actor, UUID.randomUUID(), "FAKE", "TEST", "others",
                Timestamp.from(PAID_AT), Timestamp.from(PAID_AT)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("do not match their refunds");
        assertThat(refundCount()).isZero();
    }

    @Test
    void aPaymentWhoseCountersDisagreeWithItsRefundsRollsTheTransactionBack() {
        assertThatThrownBy(() -> jdbc.update(
                "update payments set refunded_centavos = 20000 where id = ?", order.paymentId()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("do not match their refunds");
        assertThat(jdbc.queryForObject("select refunded_centavos from payments where id = ?", Long.class,
                order.paymentId())).isZero();
    }

    @Test
    void aRefundAndItsCountersWrittenTogetherAreAccepted() {
        UUID refundId = insertRefund(20_000, "SUCCEEDED");

        assertThat(statusOf(refundId)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("select refunded_centavos from payments where id = ?", Long.class,
                order.paymentId())).isEqualTo(20_000);
    }

    @Test
    void anOverRefundIsRefusedEvenWithTheServiceBypassed() {
        // The payment took 45,000. Two refunds of 30,000 would take 60,000 back.
        insertRefund(30_000, "SUCCEEDED");

        assertThatThrownBy(() -> insertRefund(30_000, "SUCCEEDED"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("payments_refund_within_amount");
        assertThat(jdbc.queryForObject("select refunded_centavos from payments where id = ?", Long.class,
                order.paymentId())).isEqualTo(30_000);
    }

    @Test
    void refundedAndPendingTogetherCannotExceedWhatThePaymentTook() {
        insertRefund(30_000, "SUCCEEDED");

        assertThatThrownBy(() -> insertRefund(20_000, "REQUESTED"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("payments_refund_within_amount");
    }

    // --------------------------------------------------------------------------------- the caller-key index

    @Test
    void oneCallerKeyNamesAtMostOneActOfARestaurantWhileAPassWithNoKeyIsUnbounded() {
        UUID key = UUID.randomUUID();
        insertAction(null, "CANCEL_UNPAID", key);

        assertThatThrownBy(() -> insertAction(null, "CANCEL_UNPAID", key))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("order_staff_actions_client_request_key");

        // The expiry pass writes its own rows with no key at all, and there may be any number of them.
        insertAction(null, "CANCEL_UNPAID", null);
        insertAction(null, "CANCEL_UNPAID", null);
        insertAction(null, "CANCEL_UNPAID", null);
        assertThat(jdbc.queryForObject(
                "select count(*) from order_staff_actions where client_request_id is null", Integer.class))
                .isEqualTo(3);
    }

    @Test
    void anotherRestaurantMayUseTheSameCallerKey() {
        UUID key = UUID.randomUUID();
        insertAction(null, "CANCEL_UNPAID", key);
        UUID azul = RefundItFixtures.restaurant(jdbc, "casa-azul-" + UUID.randomUUID());
        UUID azulTable = RefundItFixtures.table(jdbc, azul, "Table 9");
        StaffTestTokens.issueFor(jwtService, jdbc, azul, List.of("ADMIN"));
        UUID azulActor = jdbc.queryForObject("select id from staff_users where restaurant_id = ? limit 1",
                UUID.class, azul);
        SeededOrder azulOrder = RefundItFixtures.paidOrder(jdbc, azul, azulTable, 1, PAID_AT,
                List.of(new Line("Adobo", 1, 20_000)));

        jdbc.update("""
                insert into order_staff_actions (id, restaurant_id, order_id, action, reason_code, note, actor_id,
                                                 refund_id, client_request_id, created_at)
                values (?, ?, ?, 'CANCEL_UNPAID', 'WRONG_ORDER', null, ?, null, ?, now())
                """, UUID.randomUUID(), azul, azulOrder.orderId(), azulActor, key);

        assertThat(jdbc.queryForObject("select count(*) from order_staff_actions where client_request_id = ?",
                Integer.class, key)).isEqualTo(2);
    }

    @Test
    void anActionCannotNameARefundOfAnotherRestaurantOrAnActorWhoIsNotTheirs() {
        UUID azul = RefundItFixtures.restaurant(jdbc, "casa-azul-" + UUID.randomUUID());
        UUID azulTable = RefundItFixtures.table(jdbc, azul, "Table 11");
        StaffTestTokens.issueFor(jwtService, jdbc, azul, List.of("ADMIN"));
        UUID azulActor = jdbc.queryForObject("select id from staff_users where restaurant_id = ? limit 1",
                UUID.class, azul);
        SeededOrder azulOrder = RefundItFixtures.paidOrder(jdbc, azul, azulTable, 91, PAID_AT,
                List.of(new Line("Adobo", 1, 20_000)));

        assertThatThrownBy(() -> jdbc.update("""
                insert into order_staff_actions (id, restaurant_id, order_id, action, reason_code, note, actor_id,
                                                 refund_id, client_request_id, created_at)
                values (?, ?, ?, 'CANCEL_UNPAID', 'WRONG_ORDER', null, ?, null, ?, now())
                """, UUID.randomUUID(), casa, order.orderId(), azulActor, UUID.randomUUID()))
                .as("an actor from another restaurant").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                insert into order_staff_actions (id, restaurant_id, order_id, action, reason_code, note, actor_id,
                                                 refund_id, client_request_id, created_at)
                values (?, ?, ?, 'CANCEL_UNPAID', 'WRONG_ORDER', null, ?, null, ?, now())
                """, UUID.randomUUID(), casa, azulOrder.orderId(), actor, UUID.randomUUID()))
                .as("an order from another restaurant").isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aRefundCannotNameAnotherRestaurantsOrderPaymentSnapshotOrStaffMember() {
        UUID azul = RefundItFixtures.restaurant(jdbc, "casa-azul-" + UUID.randomUUID());
        UUID azulTable = RefundItFixtures.table(jdbc, azul, "Table 9");
        StaffTestTokens.issueFor(jwtService, jdbc, azul, List.of("ADMIN"));
        UUID azulActor = jdbc.queryForObject("select id from staff_users where restaurant_id = ? limit 1",
                UUID.class, azul);
        SeededOrder azulOrder = RefundItFixtures.paidOrder(jdbc, azul, azulTable, 1, PAID_AT,
                List.of(new Line("Adobo", 1, 20_000)));

        // Each of the four composite foreign keys, one borrowed row at a time, under this restaurant's id.
        List<Object[]> borrowed = List.of(
                new Object[] {azulOrder.orderId(), order.paymentId(), order.snapshotId(), actor},
                new Object[] {order.orderId(), azulOrder.paymentId(), order.snapshotId(), actor},
                new Object[] {order.orderId(), order.paymentId(), azulOrder.snapshotId(), actor},
                new Object[] {order.orderId(), order.paymentId(), order.snapshotId(), azulActor});
        for (Object[] row : borrowed) {
            assertThatThrownBy(() -> jdbc.update(insertRefundSql(), UUID.randomUUID(), casa, row[0], row[1],
                    row[2], "AMOUNT", "SUCCEEDED", 10_000L, 10_000L, 0L, 0L, 0L, "WRONG_ORDER", row[3],
                    UUID.randomUUID(), "FAKE", "TEST", "others", Timestamp.from(PAID_AT),
                    Timestamp.from(PAID_AT)))
                    .as("borrowed %s", row[0])
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(refundCount()).isZero();
    }

    @Test
    void aRefundLineCannotNameAnotherRestaurantsOrderItemOrRefund() {
        UUID azul = RefundItFixtures.restaurant(jdbc, "casa-azul-" + UUID.randomUUID());
        UUID azulTable = RefundItFixtures.table(jdbc, azul, "Table 9");
        StaffTestTokens.issueFor(jwtService, jdbc, azul, List.of("ADMIN"));
        SeededOrder azulOrder = RefundItFixtures.paidOrder(jdbc, azul, azulTable, 1, PAID_AT,
                List.of(new Line("Adobo", 1, 20_000)));
        UUID ours = insertRefund(20_000, "SUCCEEDED");

        assertThatThrownBy(() -> insertLine(casa, ours, azulOrder.orderId(), azulOrder.line(0)))
                .as("another restaurant's order item")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertLine(azul, ours, azulOrder.orderId(), azulOrder.line(0)))
                .as("our refund under their restaurant id")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ------------------------------------------------------------------------------------- the lock order

    @Test
    void twoWritersTakingTheRefundRowThenThePaymentSerialiseRatherThanDeadlock() throws Exception {
        UUID first = insertRefund(10_000, "REQUESTED");
        UUID second = insertRefund(5_000, "REQUESTED");
        CountDownLatch bothStarted = new CountDownLatch(2);
        CountDownLatch done = new CountDownLatch(2);
        List<Throwable> failures = new java.util.concurrent.CopyOnWriteArrayList<>();

        // Both settle a refund of the same payment, and both take the refund row before the payment, which is the
        // order D14 states. Interleaved the other way round this is a deadlock.
        for (UUID refundId : List.of(first, second)) {
            Thread.ofPlatform().start(() -> {
                try {
                    bothStarted.countDown();
                    bothStarted.await(20, TimeUnit.SECONDS);
                    jdbc.execute("""
                            do $$
                            declare
                                settled bigint;
                            begin
                                perform 1 from order_refunds where id = '%s' for update;
                                perform pg_sleep(0.2);
                                perform 1 from payments where id = '%s' for update;
                                update order_refunds
                                   set status = 'SUCCEEDED', settled_at = now(), lease_expires_at = null,
                                       next_attempt_at = null
                                 where id = '%s';
                                select amount_centavos into settled from order_refunds where id = '%s';
                                update payments
                                   set refunded_centavos = refunded_centavos + settled,
                                       refund_pending_centavos = refund_pending_centavos - settled
                                 where id = '%s';
                            end $$;
                            """.formatted(refundId, order.paymentId(), refundId, refundId, order.paymentId()));
                } catch (Throwable failure) {
                    failures.add(failure);
                } finally {
                    done.countDown();
                }
            });
        }

        assertThat(done.await(60, TimeUnit.SECONDS)).isTrue();
        assertThat(failures).isEmpty();
        assertThat(jdbc.queryForObject("select refunded_centavos from payments where id = ?", Long.class,
                order.paymentId())).isEqualTo(15_000);
        assertThat(jdbc.queryForObject("select refund_pending_centavos from payments where id = ?", Long.class,
                order.paymentId())).isZero();
    }

    @Test
    void aLeaseIsOnlyEverHeldByARefundThatIsStillWaiting() {
        UUID refundId = insertRefund(10_000, "REQUESTED");
        jdbc.update("update order_refunds set lease_expires_at = now() + interval '30 seconds' where id = ?",
                refundId);

        // Settling it clears the lease in the same statement, which the constraint requires.
        settle(refundId, "SUCCEEDED", Instant.now());

        assertThat(jdbc.queryForObject("select lease_expires_at from order_refunds where id = ?", Timestamp.class,
                refundId)).isNull();
        assertThatThrownBy(() -> jdbc.update(
                "update order_refunds set lease_expires_at = now() + interval '30 seconds' where id = ?", refundId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("order_refunds_lease_only_while_unsettled");
        assertThat(jdbc.queryForObject(
                "select count(*) from order_refunds where status in ('SUCCEEDED', 'FAILED') "
                        + "and lease_expires_at is not null", Integer.class)).isZero();
    }

    // --------------------------------------------------------------------------------------------- helpers

    /** One refund of this order's payment, with the payment's counters moved in the same statement. */
    private UUID insertRefund(long amountCentavos, String status) {
        UUID refundId = UUID.randomUUID();
        boolean settled = "SUCCEEDED".equals(status) || "FAILED".equals(status);
        jdbc.update("""
                with inserted as (
                    insert into order_refunds (id, restaurant_id, order_id, payment_id, resulting_snapshot_id,
                                               kind, status, amount_centavos, gross_centavos,
                                               merchant_discount_centavos, vat_exempt_centavos,
                                               statutory_discount_centavos, currency, reason_code, actor_id,
                                               client_request_id, provider, environment, provider_reason,
                                               requested_at, settled_at, created_at, updated_at)
                    values (?, ?, ?, ?, ?, 'AMOUNT', ?, ?, ?, 0, 0, 0, 'PHP', 'WRONG_ORDER', ?, ?, 'FAKE',
                            'TEST', 'others', now(), ?, now(), now())
                 returning amount_centavos, status
                )
                update payments p
                   set refunded_centavos = p.refunded_centavos
                           + case when i.status = 'SUCCEEDED' then i.amount_centavos else 0 end,
                       refund_pending_centavos = p.refund_pending_centavos
                           + case when i.status in ('REQUESTED', 'PENDING') then i.amount_centavos else 0 end,
                       updated_at = now()
                  from inserted i
                 where p.id = ?
                """, refundId, casa, order.orderId(), order.paymentId(), order.snapshotId(), status,
                amountCentavos, amountCentavos, actor, UUID.randomUUID(),
                settled ? Timestamp.from(Instant.now()) : null, order.paymentId());
        return refundId;
    }

    /** One line of a refund, written straight, so the composite foreign keys answer for themselves. */
    private void insertLine(UUID restaurantId, UUID refundId, UUID orderId, UUID orderItemId) {
        jdbc.update("""
                insert into order_refund_lines (id, restaurant_id, order_id, refund_id, order_item_id, quantity,
                                                gross_centavos, amount_centavos, created_at)
                values (?, ?, ?, ?, ?, 1, 20000, 20000, now())
                """, UUID.randomUUID(), restaurantId, orderId, refundId, orderItemId);
    }

    /** The insert alone, for the case that proves the deferred trigger refuses a refund with no counter move. */
    private static String insertRefundSql() {
        return """
                insert into order_refunds (id, restaurant_id, order_id, payment_id, resulting_snapshot_id, kind,
                                           status, amount_centavos, gross_centavos, merchant_discount_centavos,
                                           vat_exempt_centavos, statutory_discount_centavos, currency,
                                           reason_code, actor_id, client_request_id, provider, environment,
                                           provider_reason, requested_at, settled_at, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PHP', ?, ?, ?, ?, ?, ?, ?, ?, now(), now())
                """;
    }

    /** Moves one refund forward and keeps the payment's counters with it, in one statement. */
    private void settle(UUID refundId, String status, Instant settledAt) {
        jdbc.update("""
                with moved as (
                    update order_refunds
                       set status = ?, settled_at = ?, lease_expires_at = null, next_attempt_at = null,
                           failure_code = case when ? = 'FAILED' then 'PROVIDER_FAILED' else failure_code end,
                           updated_at = now()
                     where id = ?
                 returning amount_centavos, status
                )
                update payments p
                   set refunded_centavos = p.refunded_centavos
                           + case when m.status = 'SUCCEEDED' then m.amount_centavos else 0 end,
                       refund_pending_centavos = p.refund_pending_centavos
                           - case when m.status in ('SUCCEEDED', 'FAILED') then m.amount_centavos else 0 end,
                       updated_at = now()
                  from moved m
                 where p.id = ?
                """, status, settledAt == null ? null : Timestamp.from(settledAt), status, refundId,
                order.paymentId());
    }

    private UUID insertAction(UUID refundId, String action, UUID clientRequestId) {
        UUID actionId = UUID.randomUUID();
        jdbc.update("""
                insert into order_staff_actions (id, restaurant_id, order_id, action, reason_code, note, actor_id,
                                                 refund_id, client_request_id, created_at)
                values (?, ?, ?, ?, 'WRONG_ORDER', null, ?, ?, ?, now())
                """, actionId, casa, order.orderId(), action, actor, refundId, clientRequestId);
        return actionId;
    }

    private String statusOf(UUID refundId) {
        return jdbc.queryForObject("select status from order_refunds where id = ?", String.class, refundId);
    }

    private int refundCount() {
        return jdbc.queryForObject("select count(*) from order_refunds where order_id = ?", Integer.class,
                order.orderId());
    }
}
