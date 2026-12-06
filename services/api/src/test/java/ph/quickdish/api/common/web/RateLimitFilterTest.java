package ph.quickdish.api.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.common.security.ClientIpResolver;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.web.RateLimitProperties.Rule;

class RateLimitFilterTest {

    private static final Duration WINDOW = Duration.ofMinutes(1);
    // One limit per category, all different, so a status alone says which budget was spent.
    private static final int PUBLIC_READ = 5;
    private static final int PUBLIC_WRITE = 4;
    private static final int AUTH = 3;
    private static final int STAFF = 2;
    private static final int OTHER = 1;

    private static final String SCENE = "AbCdEfGhIjKlMnOpQrStUvWxYz012345";
    private static final String MENU = "/api/public/v1/tables/" + SCENE + "/menu";
    private static final String CHECKOUT = "/api/public/v1/tables/" + SCENE + "/checkout";
    private static final String LOGIN = "/api/staff/v1/auth/login";
    private static final String STAFF_ORDERS = "/api/staff/v1/orders";
    private static final String CASA = "0b3c9f3a-5d2e-4c55-8f1e-2a3b4c5d6e7f";
    private static final String AZUL = "1c2d3e4f-0000-4000-8000-00000000abcd";
    private static final String ANA = "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10";
    private static final String BEN = "5f4e3d2c-1b0a-4999-8888-777766665555";

    private final Clock clock = Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final QuickDishMetrics metrics = new QuickDishMetrics(registry);

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    private RateLimitFilter filter(String trustedProxies) {
        return filter(trustedProxies, true);
    }

    private RateLimitFilter filter(String trustedProxies, boolean enabled) {
        RateLimitProperties properties = new RateLimitProperties(enabled, 1_000,
                new Rule(PUBLIC_READ, WINDOW), new Rule(PUBLIC_WRITE, WINDOW), new Rule(AUTH, WINDOW),
                new Rule(STAFF, WINDOW), new Rule(OTHER, WINDOW));
        return new RateLimitFilter(properties, new ClientIpResolver(trustedProxies), clock, metrics);
    }

    private static MockHttpServletRequest request(String method, String path, String remoteAddr) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRemoteAddr(remoteAddr);
        return request;
    }

    /** One request through the filter, reporting whether it reached the chain. */
    private Outcome run(RateLimitFilter filter, MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return new Outcome(response, chain.getRequest() != null);
    }

    private Outcome run(RateLimitFilter filter, String method, String path, String remoteAddr) throws Exception {
        return run(filter, request(method, path, remoteAddr));
    }

    /** Spends a whole budget, asserting every request of it reached the chain. */
    private void spendBudget(RateLimitFilter filter, String method, String path, String remoteAddr, int limit)
            throws Exception {
        for (int i = 0; i < limit; i++) {
            assertThat(run(filter, method, path, remoteAddr).admitted()).as("%s %s request %d", method, path, i)
                    .isTrue();
        }
    }

    private double rejections(String category) {
        var counter = registry.find("quickdish.ratelimit.rejected").tag("category", category).counter();
        return counter == null ? 0 : counter.count();
    }

    private void authenticateStaff(String restaurantId, String subject) {
        Jwt jwt = Jwt.withTokenValue("header.payload.signature")
                .header("alg", "HS256")
                .subject(subject)
                .claim(JwtService.CLAIM_RESTAURANT_ID, restaurantId)
                .claim(JwtService.CLAIM_ROLES, List.of("ADMIN"))
                .issuedAt(clock.instant())
                .expiresAt(clock.instant().plus(Duration.ofMinutes(15)))
                .build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    }

    private record Outcome(MockHttpServletResponse response, boolean admitted) {
        int status() {
            return response.getStatus();
        }

        String header(String name) {
            return response.getHeader(name);
        }
    }

    // ------------------------------------------------------------------- operational and provider traffic

    @Test
    void theExcludedPrefixesAreNeverLimitedHoweverOftenTheyAreCalled() throws Exception {
        RateLimitFilter filter = filter("");

        for (String path : List.of("/actuator/health", "/actuator/prometheus", "/api/internal/v1/restaurants",
                "/api/webhooks/paymongo/test", "/api/webhooks/paymongo/live", "/api/test/v1/fixtures/menu")) {
            for (int i = 0; i < 20; i++) {
                Outcome outcome = run(filter, "POST", path, "203.0.113.5");
                assertThat(outcome.admitted()).as("%s request %d", path, i).isTrue();
                assertThat(outcome.status()).isEqualTo(200);
            }
        }

        assertThat(registry.find("quickdish.ratelimit.rejected").counter())
                .as("no budget was even opened for excluded traffic").isNull();
        assertThat(filter.trackedKeys()).isZero();
    }

    @Test
    void aPathThatOnlyLooksLikeAnExcludedPrefixIsStillLimited() throws Exception {
        RateLimitFilter filter = filter("");

        spendBudget(filter, "GET", "/api/internalfoo", "203.0.113.5", OTHER);

        assertThat(run(filter, "GET", "/api/internalfoo", "203.0.113.5").status()).isEqualTo(429);
    }

    // --------------------------------------------------------------------------------------- categories

    @Test
    void publicReadsAndPublicWritesSpendSeparateBudgets() throws Exception {
        RateLimitFilter filter = filter("");

        spendBudget(filter, "GET", MENU, "203.0.113.5", PUBLIC_READ);
        assertThat(run(filter, "GET", MENU, "203.0.113.5").status()).isEqualTo(429);
        assertThat(run(filter, "HEAD", MENU, "203.0.113.5").status()).as("HEAD reads the same budget")
                .isEqualTo(429);

        spendBudget(filter, "POST", CHECKOUT, "203.0.113.5", PUBLIC_WRITE);

        Outcome refusedWrite = run(filter, "POST", CHECKOUT, "203.0.113.5");
        assertThat(refusedWrite.status()).isEqualTo(429);
        assertThat(refusedWrite.header("RateLimit-Limit")).isEqualTo(String.valueOf(PUBLIC_WRITE));
        assertThat(rejections("public-read")).isEqualTo(2);
        assertThat(rejections("public-write")).isEqualTo(1);
    }

    @Test
    void anAuthenticationPathIsCountedAsAuthEvenWhenTheRequestCarriesAVerifiedToken() throws Exception {
        RateLimitFilter filter = filter("");
        authenticateStaff(CASA, ANA);

        // The staff budget is only 2; the third attempt proves the auth budget was the one spent.
        spendBudget(filter, "POST", LOGIN, "203.0.113.5", AUTH);

        Outcome refused = run(filter, "POST", LOGIN, "203.0.113.5");
        assertThat(refused.status()).isEqualTo(429);
        assertThat(refused.header("RateLimit-Limit")).isEqualTo(String.valueOf(AUTH));
        assertThat(rejections("auth")).isEqualTo(1);
        assertThat(rejections("staff")).isZero();
    }

    @Test
    void anAuthenticatedStaffRequestIsKeyedByRestaurantAndStaffMemberNotByAddress() throws Exception {
        RateLimitFilter filter = filter("");

        authenticateStaff(CASA, ANA);
        spendBudget(filter, "GET", STAFF_ORDERS, "203.0.113.5", STAFF);
        assertThat(run(filter, "GET", STAFF_ORDERS, "203.0.113.5").status()).as("one member, one budget")
                .isEqualTo(429);
        assertThat(run(filter, "GET", STAFF_ORDERS, "198.51.100.9").status())
                .as("the same member from another address is still out of budget").isEqualTo(429);

        authenticateStaff(CASA, BEN);
        assertThat(run(filter, "GET", STAFF_ORDERS, "203.0.113.5").admitted())
                .as("a colleague has their own budget").isTrue();

        authenticateStaff(AZUL, ANA);
        assertThat(run(filter, "GET", STAFF_ORDERS, "203.0.113.5").admitted())
                .as("another restaurant has its own budget").isTrue();

        assertThat(rejections("staff")).isEqualTo(2);
    }

    @Test
    void anUnauthenticatedStaffRequestFallsIntoOtherAndIsKeyedByAddress() throws Exception {
        RateLimitFilter filter = filter("");

        spendBudget(filter, "GET", STAFF_ORDERS, "203.0.113.5", OTHER);

        Outcome refused = run(filter, "GET", STAFF_ORDERS, "203.0.113.5");
        assertThat(refused.status()).isEqualTo(429);
        assertThat(refused.header("RateLimit-Limit")).isEqualTo(String.valueOf(OTHER));
        assertThat(run(filter, "GET", STAFF_ORDERS, "203.0.113.6").admitted())
                .as("another address has its own budget").isTrue();
        assertThat(rejections("other")).isEqualTo(1);
        assertThat(rejections("staff")).isZero();
    }

    // -------------------------------------------------------------------------- who the client is

    @Test
    void twoClientsBehindOneTrustedProxyDoNotShareABudget() throws Exception {
        RateLimitFilter filter = filter("10.0.0.0/8");

        for (int i = 0; i < PUBLIC_READ; i++) {
            assertThat(run(filter, forwarded("10.1.1.1", "198.51.100.7")).admitted()).isTrue();
        }
        assertThat(run(filter, forwarded("10.1.1.1", "198.51.100.7")).status()).isEqualTo(429);

        assertThat(run(filter, forwarded("10.1.1.1", "198.51.100.8")).admitted())
                .as("the next diner behind the same proxy").isTrue();
    }

    @Test
    void aForgedForwardingHeaderFromAnUntrustedPeerIsIgnored() throws Exception {
        RateLimitFilter filter = filter("10.0.0.0/8");

        for (int i = 0; i < PUBLIC_READ; i++) {
            // Each attempt claims a different client; none of them is trusted, so all spend the peer's budget.
            assertThat(run(filter, forwarded("203.0.113.9", "198.51.100." + (10 + i))).admitted()).isTrue();
        }

        assertThat(run(filter, forwarded("203.0.113.9", "198.51.100.99")).status()).isEqualTo(429);
        assertThat(run(filter, request("GET", MENU, "203.0.113.9")).status()).isEqualTo(429);
    }

    private static MockHttpServletRequest forwarded(String peer, String client) {
        MockHttpServletRequest request = request("GET", MENU, peer);
        request.addHeader("X-Forwarded-For", client);
        return request;
    }

    // ------------------------------------------------------------------------------ the refusal itself

    @Test
    void aRefusalIsTheSharedProblemDocumentWithEveryRetryHeader() throws Exception {
        RateLimitFilter filter = filter("");
        spendBudget(filter, "GET", MENU, "203.0.113.5", PUBLIC_READ);
        MockHttpServletRequest request = request("GET", MENU, "203.0.113.5");
        request.addHeader("X-Request-ID", "diner-req-1");

        Outcome refused = run(filter, request);

        assertThat(refused.status()).isEqualTo(429);
        assertThat(refused.admitted()).as("the controller is never reached").isFalse();
        assertThat(refused.response.getContentType()).startsWith("application/problem+json");
        assertThat(Long.parseLong(refused.header("Retry-After"))).isGreaterThanOrEqualTo(1);
        assertThat(refused.header("Cache-Control")).isEqualTo("no-store");
        assertThat(refused.header("X-Request-ID")).isEqualTo("diner-req-1");
        assertThat(refused.header("RateLimit-Limit")).isEqualTo(String.valueOf(PUBLIC_READ));
        assertThat(refused.header("RateLimit-Remaining")).isEqualTo("0");
        assertThat(refused.header("RateLimit-Reset")).isEqualTo(refused.header("Retry-After"));
        assertThat(refused.response.getContentAsString())
                .contains("\"type\":\"urn:quickdish:problem:too-many-requests\"",
                        "\"title\":\"Too Many Requests\"", "\"status\":429",
                        "\"detail\":\"Too many requests. Try again later.\"",
                        "\"instance\":\"" + MENU + "\"", "\"requestId\":\"diner-req-1\"")
                .doesNotContain("203.0.113.5");
        assertThat(registry.get("quickdish.ratelimit.tracked.keys").gauge().value())
                .as("the bound on the limiter's memory is published on a refusal").isPositive();
    }

    @Test
    void everyCategoryReportsItsOwnRejectionTag() throws Exception {
        RateLimitFilter filter = filter("");
        String address = "203.0.113.5";

        spendBudget(filter, "GET", MENU, address, PUBLIC_READ);
        run(filter, "GET", MENU, address);
        spendBudget(filter, "POST", CHECKOUT, address, PUBLIC_WRITE);
        run(filter, "POST", CHECKOUT, address);
        spendBudget(filter, "POST", LOGIN, address, AUTH);
        run(filter, "POST", LOGIN, address);
        spendBudget(filter, "GET", STAFF_ORDERS, address, OTHER);
        run(filter, "GET", STAFF_ORDERS, address);
        authenticateStaff(CASA, ANA);
        spendBudget(filter, "GET", "/api/staff/v1/kitchen/orders", address, STAFF);
        run(filter, "GET", "/api/staff/v1/kitchen/orders", address);

        for (String category : List.of("public-read", "public-write", "auth", "staff", "other")) {
            assertThat(rejections(category)).as(category).isEqualTo(1);
        }
        assertThat(registry.find("quickdish.ratelimit.untracked").counter()).as("the table never filled").isNull();
    }

    @Test
    void theKillSwitchLetsEveryRequestThrough() throws Exception {
        RateLimitFilter filter = filter("", false);

        for (int i = 0; i < 50; i++) {
            assertThat(run(filter, "GET", MENU, "203.0.113.5").admitted()).isTrue();
            assertThat(run(filter, "POST", CHECKOUT, "203.0.113.5").admitted()).isTrue();
            assertThat(run(filter, "POST", LOGIN, "203.0.113.5").admitted()).isTrue();
            assertThat(run(filter, "GET", STAFF_ORDERS, "203.0.113.5").admitted()).isTrue();
        }

        assertThat(registry.find("quickdish.ratelimit.rejected").counter()).isNull();
        assertThat(filter.trackedKeys()).isZero();
    }
}
