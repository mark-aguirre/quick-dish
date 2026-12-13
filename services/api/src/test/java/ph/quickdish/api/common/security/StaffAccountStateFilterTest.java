package ph.quickdish.api.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.FilterChain;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * What makes "lose access immediately" true: a verified access token whose account may no longer act is refused
 * on the very next request, instead of working for the rest of its fifteen minutes.
 */
class StaffAccountStateFilterTest {

    private static final UUID RESTAURANT = UUID.fromString("0b3c9f3a-5d2e-4c55-8f1e-2a3b4c5d6e7f");
    private static final UUID USER = UUID.fromString("7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10");

    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/staff/v1/kitchen/orders");
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static Jwt jwt(String restaurantId, String subject, List<String> roles) {
        Jwt.Builder builder = Jwt.withTokenValue("header.payload.signature")
                .header("alg", "HS256")
                .issuedAt(Instant.parse("2027-03-14T09:00:00Z"))
                .expiresAt(Instant.parse("2027-03-14T09:15:00Z"));
        if (subject != null) {
            builder.subject(subject);
        }
        if (restaurantId != null) {
            builder.claim(JwtService.CLAIM_RESTAURANT_ID, restaurantId);
        }
        if (roles != null) {
            builder.claim(JwtService.CLAIM_ROLES, roles);
        }
        return builder.build();
    }

    private static void authenticate(Jwt token) {
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(token, List.of(new SimpleGrantedAuthority("ROLE_KITCHEN"))));
    }

    @Test
    void aRequestWithNoStaffTokenPassesUntouched() throws Exception {
        AtomicBoolean reached = new AtomicBoolean();
        StaffAccountStateFilter filter = new StaffAccountStateFilter(failingChecker());

        filter.doFilter(request, response, chain(reached));

        assertThat(reached).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void anAuthenticationThatIsNotAStaffJwtPassesUntouched() throws Exception {
        AtomicBoolean reached = new AtomicBoolean();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("operator", "key", List.of()));
        StaffAccountStateFilter filter = new StaffAccountStateFilter(failingChecker());

        filter.doFilter(request, response, chain(reached));

        assertThat(reached).isTrue();
    }

    @Test
    void anAllowedAccountReachesTheRestOfTheChainWithTheClaimsAsThePolicySawThem() throws Exception {
        AtomicBoolean reached = new AtomicBoolean();
        authenticate(jwt(RESTAURANT.toString(), USER.toString(), List.of("KITCHEN", "ADMIN")));
        RecordingChecker checker = new RecordingChecker(StaffAccessChecker.Decision.ALLOWED);
        StaffAccountStateFilter filter = new StaffAccountStateFilter(checker);

        filter.doFilter(request, response, chain(reached));

        assertThat(reached).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(checker.restaurantId).isEqualTo(RESTAURANT);
        assertThat(checker.userId).isEqualTo(USER);
        assertThat(checker.roles).containsExactlyInAnyOrder("KITCHEN", "ADMIN");
    }

    @Test
    void anEndedSessionIsRefusedWithTheProblemTypeTheConsoleBranchesOnAndTheChainIsNeverCalled()
            throws Exception {
        AtomicBoolean reached = new AtomicBoolean();
        authenticate(jwt(RESTAURANT.toString(), USER.toString(), List.of("KITCHEN")));
        StaffAccountStateFilter filter = new StaffAccountStateFilter(
                new RecordingChecker(StaffAccessChecker.Decision.SESSION_ENDED));

        filter.doFilter(request, response, chain(reached));

        assertThat(reached).as("a refused request never reaches a controller").isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getCharacterEncoding()).isEqualToIgnoringCase("UTF-8");
        assertThat(response.getContentAsString())
                .contains("\"type\":\"urn:quickdish:problem:session-ended\"")
                .contains("\"status\":401")
                .contains("Your access has changed. Sign in again.");
        assertThat(SecurityContextHolder.getContext().getAuthentication())
                .as("the refused identity is not left behind for anything else to read").isNull();
    }

    @Test
    void theRefusalNeverEchoesTheTokenOrTheAccount() throws Exception {
        authenticate(jwt(RESTAURANT.toString(), USER.toString(), List.of("ADMIN")));
        StaffAccountStateFilter filter = new StaffAccountStateFilter(
                new RecordingChecker(StaffAccessChecker.Decision.SESSION_ENDED));

        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getContentAsString())
                .doesNotContain("header.payload.signature")
                .doesNotContain(USER.toString())
                .doesNotContain(RESTAURANT.toString())
                .doesNotContain("ADMIN");
    }

    @Test
    void anIncompleteTokenIsLeftToTheRestOfTheChainRatherThanCheckedAgainstAnAccount() throws Exception {
        for (Map<String, String> incomplete : List.of(
                Map.of("restaurant", "", "subject", USER.toString()),
                Map.of("restaurant", RESTAURANT.toString(), "subject", ""),
                Map.of("restaurant", "not-a-uuid", "subject", USER.toString()),
                Map.of("restaurant", RESTAURANT.toString(), "subject", "not-a-uuid"))) {
            AtomicBoolean reached = new AtomicBoolean();
            MockHttpServletResponse fresh = new MockHttpServletResponse();
            String restaurant = incomplete.get("restaurant");
            String subject = incomplete.get("subject");
            authenticate(jwt(restaurant.isEmpty() ? null : restaurant, subject.isEmpty() ? null : subject,
                    List.of("ADMIN")));
            StaffAccountStateFilter filter = new StaffAccountStateFilter(failingChecker());

            filter.doFilter(new MockHttpServletRequest("GET", "/api/staff/v1/kitchen/orders"), fresh,
                    chain(reached));

            assertThat(reached).as("%s", incomplete).isTrue();
            assertThat(fresh.getStatus()).isEqualTo(200);
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void aTokenWithNoRolesClaimIsCheckedAgainstAnEmptyRoleSetRatherThanSkipped() throws Exception {
        AtomicBoolean reached = new AtomicBoolean();
        authenticate(jwt(RESTAURANT.toString(), USER.toString(), null));
        RecordingChecker checker = new RecordingChecker(StaffAccessChecker.Decision.SESSION_ENDED);
        StaffAccountStateFilter filter = new StaffAccountStateFilter(checker);

        filter.doFilter(request, response, chain(reached));

        assertThat(checker.roles).isEmpty();
        assertThat(reached).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    private static FilterChain chain(AtomicBoolean reached) {
        return (servletRequest, servletResponse) -> reached.set(true);
    }

    /** A checker that must never be called; calling it is the failure. */
    private static StaffAccessChecker failingChecker() {
        return (restaurantId, userId, roles) -> {
            throw new AssertionError("The account state was read for a request that carries no staff token");
        };
    }

    private static final class RecordingChecker implements StaffAccessChecker {
        private final Decision decision;
        private UUID restaurantId;
        private UUID userId;
        private Set<String> roles;

        private RecordingChecker(Decision decision) {
            this.decision = decision;
        }

        @Override
        public Decision check(UUID restaurantId, UUID userId, Set<String> tokenRoles) {
            this.restaurantId = restaurantId;
            this.userId = userId;
            this.roles = tokenRoles;
            return decision;
        }
    }
}
