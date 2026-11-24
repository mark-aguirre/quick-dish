package ph.quickdish.api.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.FilterChain;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import ph.quickdish.api.common.security.ClientIpResolver;

class PublicRateLimitFilterTest {

    private static final String SCENE = "AbCdEfGhIjKlMnOpQrStUvWxYz012345";
    private static final int CLIENT_BUDGET = 10;
    private static final String MENU = "/api/public/v1/tables/%s/menu";

    private final Clock clock = Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
    private final AtomicInteger reached = new AtomicInteger();

    private PublicRateLimitFilter filter(String trustedProxies) {
        return new PublicRateLimitFilter(new ClientIpResolver(trustedProxies), clock, 3, CLIENT_BUDGET,
                Duration.ofMinutes(5), 100);
    }

    private static MockHttpServletRequest request(String path, String remoteAddr) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setRemoteAddr(remoteAddr);
        return request;
    }

    /** Runs one request through the filter; the "controller" reports a failed scene resolution when asked. */
    private MockHttpServletResponse run(PublicRateLimitFilter filter, MockHttpServletRequest request,
            boolean sceneFails) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) -> {
            reached.incrementAndGet();
            if (sceneFails) {
                PublicRateLimitFilter.recordSceneFailure((jakarta.servlet.http.HttpServletRequest) req);
                ((jakarta.servlet.http.HttpServletResponse) res).setStatus(404);
            }
        };
        filter.doFilter(request, response, chain);
        return response;
    }

    private void failTimes(PublicRateLimitFilter filter, String path, String ip, int times) throws Exception {
        for (int i = 0; i < times; i++) {
            assertThat(run(filter, request(path, ip), true).getStatus()).isEqualTo(404);
        }
    }

    @Test
    void blocksTheAttemptAfterTheAllowedNumberOfFailuresWithoutReachingTheController() throws Exception {
        PublicRateLimitFilter filter = filter("");
        failTimes(filter, MENU.formatted(SCENE), "203.0.113.5", 3);
        reached.set(0);

        MockHttpServletResponse blocked = run(filter, request(MENU.formatted(SCENE), "203.0.113.5"), false);

        assertThat(blocked.getStatus()).isEqualTo(429);
        assertThat(reached).hasValue(0);
        assertThat(blocked.getContentType()).startsWith("application/problem+json");
        assertThat(blocked.getHeader("Retry-After")).isEqualTo("300");
        assertThat(blocked.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(blocked.getContentAsString())
                .contains("\"status\":429", "urn:quickdish:problem:too-many-requests", "\"requestId\":");
    }

    @Test
    void theRateLimitedBodyNeverEchoesTheTokenOrTheClientAddress() throws Exception {
        PublicRateLimitFilter filter = filter("");
        failTimes(filter, MENU.formatted(SCENE), "203.0.113.5", 3);

        String body = run(filter, request(MENU.formatted(SCENE), "203.0.113.5"), false).getContentAsString();

        assertThat(body).doesNotContain("203.0.113.5").doesNotContain("detail\":\"" + SCENE);
        assertThat(body).contains("\"detail\":\"Too many attempts. Try again later.\"");
    }

    @Test
    void requestsThatResolveAreNeverCounted() throws Exception {
        PublicRateLimitFilter filter = filter("");

        for (int i = 0; i < 20; i++) {
            assertThat(run(filter, request(MENU.formatted(SCENE), "203.0.113.5"), false).getStatus()).isEqualTo(200);
        }
    }

    @Test
    void anotherTokenFromTheSameAddressHasItsOwnBudget() throws Exception {
        PublicRateLimitFilter filter = filter("");
        failTimes(filter, MENU.formatted(SCENE), "203.0.113.5", 3);

        MockHttpServletResponse other =
                run(filter, request(MENU.formatted("ZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZZ"), "203.0.113.5"), true);

        assertThat(other.getStatus()).isEqualTo(404);
    }

    @Test
    void anotherAddressHasItsOwnBudgetForTheSameToken() throws Exception {
        PublicRateLimitFilter filter = filter("");
        failTimes(filter, MENU.formatted(SCENE), "203.0.113.5", 3);

        assertThat(run(filter, request(MENU.formatted(SCENE), "203.0.113.6"), true).getStatus()).isEqualTo(404);
    }

    @Test
    void forwardingHeadersFromAnUntrustedPeerCannotEscapeTheLimit() throws Exception {
        PublicRateLimitFilter filter = filter("10.0.0.0/8");
        failTimes(filter, MENU.formatted(SCENE), "203.0.113.5", 3);

        MockHttpServletRequest spoofed = request(MENU.formatted(SCENE), "203.0.113.5");
        spoofed.addHeader("X-Forwarded-For", "198.51.100.77");

        assertThat(run(filter, spoofed, false).getStatus()).isEqualTo(429);
    }

    @Test
    void forwardingHeadersFromATrustedProxyIdentifyTheRealClient() throws Exception {
        PublicRateLimitFilter filter = filter("10.0.0.0/8");
        for (int i = 0; i < 3; i++) {
            MockHttpServletRequest first = request(MENU.formatted(SCENE), "10.1.1.1");
            first.addHeader("X-Forwarded-For", "198.51.100.77");
            run(filter, first, true);
        }

        MockHttpServletRequest sameClient = request(MENU.formatted(SCENE), "10.1.1.1");
        sameClient.addHeader("X-Forwarded-For", "198.51.100.77");
        MockHttpServletRequest otherClient = request(MENU.formatted(SCENE), "10.1.1.1");
        otherClient.addHeader("X-Forwarded-For", "198.51.100.78");

        assertThat(run(filter, sameClient, false).getStatus()).isEqualTo(429);
        assertThat(run(filter, otherClient, true).getStatus()).isEqualTo(404);
    }

    @Test
    void percentEncodingTheTokenDoesNotCreateANewBudget() throws Exception {
        PublicRateLimitFilter filter = filter("");
        failTimes(filter, MENU.formatted(SCENE), "203.0.113.5", 3);

        String encoded = MENU.formatted("%41" + SCENE.substring(1));

        assertThat(run(filter, request(encoded, "203.0.113.5"), false).getStatus()).isEqualTo(429);
    }

    @Test
    void theProductImageRouteSharesTheSceneBudget() throws Exception {
        PublicRateLimitFilter filter = filter("");
        String image = "/api/public/v1/tables/%s/product-images/6f1c3a0e-7d2b-4f55-9a43-0d2f6e0f1a11".formatted(SCENE);
        failTimes(filter, image, "203.0.113.5", 3);

        assertThat(run(filter, request(MENU.formatted(SCENE), "203.0.113.5"), false).getStatus()).isEqualTo(429);
    }

    @Test
    void routesOutsideThePublicSceneApiAreNeverFilteredOrCounted() throws Exception {
        PublicRateLimitFilter filter = filter("");
        for (int i = 0; i < 10; i++) {
            run(filter, request("/api/staff/v1/tables", "203.0.113.5"), true);
        }

        assertThat(run(filter, request("/api/staff/v1/tables", "203.0.113.5"), false).getStatus()).isEqualTo(200);
        assertThat(reached).hasValue(11);
    }

    /** Runs one request whose "controller" resolves the scene successfully. */
    private MockHttpServletResponse runResolved(PublicRateLimitFilter filter, MockHttpServletRequest request)
            throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> {
            reached.incrementAndGet();
            PublicRateLimitFilter.recordSceneResolved((jakarta.servlet.http.HttpServletRequest) req);
        });
        return response;
    }

    private static String distinctScene(int n) {
        return "Scene%027d".formatted(n);
    }

    @Test
    void distinctTokensFromOneClientAreBlockedAtTheClientBudgetWithTheSameNonDisclosingBody() throws Exception {
        PublicRateLimitFilter filter = filter("");
        for (int i = 0; i < CLIENT_BUDGET; i++) {
            assertThat(run(filter, request(MENU.formatted(distinctScene(i)), "203.0.113.5"), true).getStatus())
                    .as("failure %d", i).isEqualTo(404);
        }
        reached.set(0);
        MockHttpServletResponse unseen =
                run(filter, request(MENU.formatted(distinctScene(999)), "203.0.113.5"), true);
        MockHttpServletResponse real = run(filter, request(MENU.formatted(SCENE), "203.0.113.5"), false);
        assertThat(unseen.getStatus()).isEqualTo(429);
        assertThat(real.getStatus()).isEqualTo(429);
        assertThat(reached).hasValue(0);
        assertThat(unseen.getContentAsString()).contains("\"detail\":\"Too many attempts. Try again later.\"")
                .doesNotContain("203.0.113.5");
        assertThat(real.getHeader("Retry-After")).isEqualTo(unseen.getHeader("Retry-After"));
        assertThat(run(filter, request(MENU.formatted(distinctScene(1000)), "203.0.113.6"), true).getStatus())
                .as("another client is unaffected").isEqualTo(404);
    }

    @Test
    void theClientBudgetLiftsWhenTheOldestFailureLeavesTheWindow() throws Exception {
        MutableClock moving = new MutableClock(Instant.parse("2030-01-01T00:00:00Z"));
        PublicRateLimitFilter filter = new PublicRateLimitFilter(new ClientIpResolver(""), moving, 3, CLIENT_BUDGET,
                Duration.ofMinutes(5), 100);
        failTimesDistinct(filter, CLIENT_BUDGET);
        assertThat(run(filter, request(MENU.formatted(distinctScene(500)), "203.0.113.5"), true).getStatus())
                .isEqualTo(429);
        moving.advance(Duration.ofMinutes(5));
        assertThat(run(filter, request(MENU.formatted(distinctScene(501)), "203.0.113.5"), true).getStatus())
                .isEqualTo(404);
    }

    private void failTimesDistinct(PublicRateLimitFilter filter, int times) throws Exception {
        for (int i = 0; i < times; i++) {
            assertThat(run(filter, request(MENU.formatted(distinctScene(i)), "203.0.113.5"), true).getStatus())
                    .isEqualTo(404);
        }
    }

    @Test
    void successfulRequestsNeitherConsumeNorRetainFailureBudget() throws Exception {
        PublicRateLimitFilter filter = filter("");
        for (int i = 0; i < 200; i++) {
            assertThat(runResolved(filter, request(MENU.formatted(SCENE), "203.0.113.5")).getStatus()).isEqualTo(200);
        }
        assertThat(filter.trackedKeys()).as("nothing retained for successes").isZero();
        failTimesDistinct(filter, CLIENT_BUDGET);
        assertThat(run(filter, request(MENU.formatted(distinctScene(900)), "203.0.113.5"), true).getStatus())
                .isEqualTo(429);
    }

    @Test
    void anExceptionAfterTheLookupResolvedGivesTheBudgetBackAndCountsNothing() throws Exception {
        PublicRateLimitFilter filter = filter("");
        for (int i = 0; i < 20; i++) {
            MockHttpServletRequest request = request(MENU.formatted(SCENE), "203.0.113.5");
            assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
                PublicRateLimitFilter.recordSceneResolved((jakarta.servlet.http.HttpServletRequest) req);
                throw new IllegalStateException("storage down");
            })).isInstanceOf(IllegalStateException.class);
        }
        assertThat(filter.trackedKeys()).isZero();
        assertThat(runResolved(filter, request(MENU.formatted(SCENE), "203.0.113.5")).getStatus()).isEqualTo(200);
    }

    @Test
    void anExceptionBeforeTheOutcomeIsKnownReleasesTheReservation() throws Exception {
        PublicRateLimitFilter filter = filter("");
        for (int i = 0; i < 20; i++) {
            MockHttpServletRequest request = request(MENU.formatted(SCENE), "203.0.113.5");
            assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
                throw new IllegalStateException("database down");
            })).isInstanceOf(IllegalStateException.class);
        }
        assertThat(filter.trackedKeys()).isZero();
    }

    @Test
    void aFailureReportedBeforeAnExceptionStillCounts() throws Exception {
        PublicRateLimitFilter filter = filter("");
        for (int i = 0; i < CLIENT_BUDGET; i++) {
            MockHttpServletRequest request = request(MENU.formatted(distinctScene(i)), "203.0.113.5");
            assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
                PublicRateLimitFilter.recordSceneFailure((jakarta.servlet.http.HttpServletRequest) req);
                throw new IllegalStateException("handler blew up after the failed lookup");
            })).isInstanceOf(IllegalStateException.class);
        }
        assertThat(run(filter, request(MENU.formatted(distinctScene(77)), "203.0.113.5"), false).getStatus())
                .isEqualTo(429);
    }

    @Test
    void simultaneousInvalidRequestsCannotAllPassTheClientBudget() throws Exception {
        PublicRateLimitFilter filter = filter("");
        int callers = 40;
        CountDownLatch gate = new CountDownLatch(1);
        AtomicInteger blocked = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<java.util.concurrent.Future<?>> done = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                MockHttpServletRequest request = request(MENU.formatted(distinctScene(i)), "203.0.113.5");
                done.add(pool.submit(() -> {
                    MockHttpServletResponse response = new MockHttpServletResponse();
                    filter.doFilter(request, response, (req, res) -> {
                        reached.incrementAndGet();
                        awaitQuietly(gate); // every admitted request is still in flight here
                        PublicRateLimitFilter.recordSceneFailure((jakarta.servlet.http.HttpServletRequest) req);
                    });
                    if (response.getStatus() == 429) {
                        blocked.incrementAndGet();
                    }
                    return null;
                }));
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (reached.get() + blocked.get() < callers && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            gate.countDown();
            for (java.util.concurrent.Future<?> future : done) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            gate.countDown();
            pool.shutdownNow();
        }
        assertThat(reached).as("requests that reached the controller").hasValue(CLIENT_BUDGET);
        assertThat(blocked).as("requests refused").hasValue(callers - CLIENT_BUDGET);
    }

    private static void awaitQuietly(CountDownLatch gate) {
        try {
            gate.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void anAttemptIsAllowedAgainOnceTheWindowHasPassed() throws Exception {
        MutableClock moving = new MutableClock(Instant.parse("2030-01-01T00:00:00Z"));
        PublicRateLimitFilter filter =
                new PublicRateLimitFilter(new ClientIpResolver(""), moving, 3, CLIENT_BUDGET, Duration.ofMinutes(5), 100);
        failTimes(filter, MENU.formatted(SCENE), "203.0.113.5", 3);
        assertThat(run(filter, request(MENU.formatted(SCENE), "203.0.113.5"), false).getStatus()).isEqualTo(429);

        moving.advance(Duration.ofMinutes(5));

        assertThat(run(filter, request(MENU.formatted(SCENE), "203.0.113.5"), false).getStatus()).isEqualTo(200);
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
