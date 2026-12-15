package ph.quickdish.api.receipt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.receipt.ReceiptItFixtures.Line;
import ph.quickdish.api.receipt.ReceiptItFixtures.SeededOrder;

/**
 * The property a receipt number must have and a sequence cannot give it: one restaurant's numbers are unique,
 * gap-free and allocated once, under real parallel transactions against a real Postgres.
 *
 * <p>Three races are run. Several first reads of <em>different</em> orders are serialized by the counter row's own
 * lock, so they take consecutive numbers. Several first reads of the <em>same</em> order race on the
 * one-receipt-per-order key, so exactly one row is written and every caller is answered with it. And a transaction
 * that takes a number and then rolls back gives it back, which is why the series has no holes.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class ReceiptNumberConcurrencyIT {

    /** Enough parallel callers to interleave, few enough to keep the pass quick. */
    private static final int CALLERS = 8;
    private static final Instant PAID_AT = Instant.now().minus(Duration.ofHours(1));

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ReceiptNumbers numbers;
    @Autowired
    private TransactionTemplate transactions;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private UUID casaTable;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casa = ReceiptItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        casaTable = ReceiptItFixtures.table(jdbc, casa, "Table 7");
    }

    @Test
    void parallelFirstReadsOfDifferentOrdersTakeConsecutiveNumbersWithNoGaps() throws Exception {
        List<SeededOrder> orders = IntStream.rangeClosed(1, CALLERS)
                .mapToObj(sequence -> ReceiptItFixtures.paidOrder(jdbc, casa, casaTable, sequence, PAID_AT,
                        List.of(Line.plain("Pancit", 1, 10_000 + sequence))))
                .toList();

        List<Response> responses = inParallel(orders.stream()
                .map(order -> (Callable<Response>) () -> receipt(order))
                .toList());

        assertThat(responses).allSatisfy(response -> assertThat(response.status()).isEqualTo(200));
        assertThat(jdbc.queryForList("select sequence_number from receipts where restaurant_id = ? "
                        + "order by sequence_number", Long.class, casa))
                .containsExactlyElementsOf(IntStream.rangeClosed(1, CALLERS).mapToObj(Long::valueOf).toList());
        assertThat(counter()).isEqualTo(CALLERS);
    }

    @Test
    void parallelFirstReadsOfTheSameOrderProduceExactlyOneReceipt() throws Exception {
        SeededOrder order = ReceiptItFixtures.paidOrder(jdbc, casa, casaTable, 1, PAID_AT,
                List.of(Line.plain("Pancit", 1, 10_000)));

        List<Response> responses = inParallel(IntStream.range(0, CALLERS)
                .mapToObj(caller -> (Callable<Response>) () -> receipt(order))
                .toList());

        assertThat(responses).allSatisfy(response -> {
            assertThat(response.status()).as(response.body()).isEqualTo(200);
            assertThat(response.<String>json("$.receiptNumber")).isEqualTo("0000000001");
        });
        assertThat(jdbc.queryForObject("select count(*) from receipts where restaurant_id = ?", Integer.class,
                casa)).isEqualTo(1);
        // Every number the losing transactions took was given back with them, so none is missing.
        assertThat(counter()).isEqualTo(1);
    }

    @Test
    void aTransactionThatTakesANumberAndRollsBackGivesItBack() {
        SeededOrder order = ReceiptItFixtures.paidOrder(jdbc, casa, casaTable, 1, PAID_AT,
                List.of(Line.plain("Pancit", 1, 10_000)));

        transactions.executeWithoutResult(status -> {
            assertThat(numbers.next(new TenantId(casa))).isEqualTo(1);
            status.setRollbackOnly();
        });

        assertThat(counter()).isNull();
        assertThat(receipt(order).<String>json("$.receiptNumber")).isEqualTo("0000000001");
        assertThat(counter()).isEqualTo(1);
    }

    private Response receipt(SeededOrder order) {
        return http.send("GET", "/api/public/v1/orders/" + order.publicId() + "/receipt", null, null,
                java.util.Map.of("X-Order-Token", order.token()));
    }

    /** Runs the calls on their own threads, all released at the same instant. */
    private static List<Response> inParallel(List<Callable<Response>> calls) throws Exception {
        CyclicBarrier start = new CyclicBarrier(calls.size());
        try (ExecutorService pool = Executors.newFixedThreadPool(calls.size())) {
            List<Future<Response>> futures = new ArrayList<>(calls.size());
            for (Callable<Response> call : calls) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            List<Response> responses = new ArrayList<>(calls.size());
            for (Future<Response> future : futures) {
                responses.add(future.get());
            }
            return responses;
        }
    }

    private Long counter() {
        List<Long> counters = jdbc.queryForList(
                "select last_number from restaurant_receipt_counters where restaurant_id = ?", Long.class, casa);
        return counters.isEmpty() ? null : counters.get(0);
    }
}
