package ph.quickdish.api.shift;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneId;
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
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The property a Z number must have and a sequence cannot give it: one restaurant's reads are numbered once,
 * consecutively and with no gaps, under real parallel requests against a real Postgres. It is
 * {@code ReceiptNumberConcurrencyIT}'s shape for the document that closes a business day.
 *
 * <p>Two managers pressing the same button at the same moment is the case: a business date is closed once, so
 * exactly one request may win, and the one that loses must not take a number with it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@TestPropertySource(properties = "quickdish.rate-limit.enabled=false")
class ZReadConcurrencyIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    private static final ZoneId MANILA = ZoneId.of("Asia/Manila");
    /** Enough parallel callers to interleave, few enough to keep the pass quick. */
    private static final int CALLERS = 6;

    @Autowired
    private JwtService jwt;
    @Autowired
    private JdbcTemplate jdbc;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private String manager;

    @BeforeEach
    void seedOneRestaurantWithAClosedDrawer() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casa = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, 'Casa Verde', true)",
                casa, "casa-verde-" + casa);
        manager = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("ADMIN"));
        openAndCloseAShift();
    }

    @Test
    void twoManagersClosingTheSameDayAtOnceProduceOneReadAndOneRefusal() throws Exception {
        LocalDate today = LocalDate.now(MANILA);

        List<Response> responses = inParallel(IntStream.range(0, CALLERS)
                .mapToObj(caller -> (Callable<Response>) () -> takeZRead(UUID.randomUUID(), today))
                .toList());

        assertThat(responses.stream().filter(response -> response.status() == 201).count())
                .as("a business date is closed once").isEqualTo(1);
        assertThat(responses).allSatisfy(response ->
                assertThat(response.status()).as(response.body()).isIn(201, 409));
        assertThat(responses.stream().filter(response -> response.status() == 409))
                .allSatisfy(refused -> assertThat(refused.<String>json("$.type"))
                        .isEqualTo("urn:quickdish:problem:business-day-locked"));
        assertThat(jdbc.queryForList("select z_number from z_reads where restaurant_id = ? order by z_number",
                Long.class, casa)).as("and takes exactly one number").containsExactly(1L);
    }

    @Test
    void aRefusedReadTakesNoNumberWithItSoTheSeriesHasNoHole() throws Exception {
        LocalDate today = LocalDate.now(MANILA);

        inParallel(IntStream.range(0, CALLERS)
                .mapToObj(caller -> (Callable<Response>) () -> takeZRead(UUID.randomUUID(), today))
                .toList());

        // Every number the losing requests took was given back with their transaction, which is what makes the
        // series gap-free: the counter and the stored rows agree, so the next read will be number two.
        assertThat(jdbc.queryForObject("select last_z_number from restaurant_shift_counters "
                        + "where restaurant_id = ?", Long.class, casa)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select count(*) from z_reads where restaurant_id = ?", Long.class, casa))
                .isEqualTo(1L);
    }

    @Test
    void aStoredReadIsTheDocumentThatWasTakenForEver() throws Exception {
        inParallel(List.of(() -> takeZRead(UUID.randomUUID(), LocalDate.now(MANILA))));

        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> jdbc.update(
                "update z_reads set business_date = business_date - 1 where restaurant_id = ?", casa)))
                .as("a Z-read a manager can edit afterwards is not a Z-read")
                .hasMessageContaining("taken once and never changes");
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> jdbc.update(
                "delete from z_reads where restaurant_id = ?", casa)))
                .hasMessageContaining("taken once and never changes");
        assertThat(jdbc.queryForObject("select count(*) from z_reads where restaurant_id = ?", Integer.class,
                casa)).isEqualTo(1);
    }

    @Test
    void oneRequestKeyPressedTwiceInParallelAnswersWithOneReadAndNeverTwo() throws Exception {
        LocalDate today = LocalDate.now(MANILA);
        UUID key = UUID.randomUUID();

        List<Response> responses = inParallel(IntStream.range(0, CALLERS)
                .mapToObj(caller -> (Callable<Response>) () -> takeZRead(key, today))
                .toList());

        assertThat(responses.stream().filter(response -> response.status() == 201).count()).isEqualTo(1);
        // Every other caller is answered from the read that key already took, or told the day is closed; neither
        // answer invents a second document.
        assertThat(responses).allSatisfy(response ->
                assertThat(response.status()).as(response.body()).isIn(200, 201, 409));
        assertThat(responses.stream()
                .filter(response -> response.status() == 200)
                .map(response -> response.<Integer>json("$.zNumber")))
                .allSatisfy(number -> assertThat(number).isEqualTo(1));
        assertThat(jdbc.queryForObject("select count(*) from z_reads where restaurant_id = ?", Integer.class,
                casa)).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------- helpers

    private void openAndCloseAShift() {
        Response opened = http.post("/api/staff/v1/shifts", manager, """
                {"clientRequestId":"%s","openingFloatCentavos":200000}""".formatted(UUID.randomUUID()));
        assertThat(opened.status()).as(opened.body()).isEqualTo(201);
        Response closed = http.post("/api/staff/v1/shifts/" + opened.<String>json("$.id") + "/close", manager, """
                {"clientRequestId":"%s","countedCentavos":200000}""".formatted(UUID.randomUUID()));
        assertThat(closed.status()).as(closed.body()).isEqualTo(200);
    }

    private Response takeZRead(UUID key, LocalDate businessDate) {
        return http.post("/api/staff/v1/z-reads", manager, """
                {"clientRequestId":"%s","businessDate":"%s"}""".formatted(key, businessDate));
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
}
