package ph.quickdish.api.common.security;

import java.time.Clock;
import java.util.Collection;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.common.web.RateLimitFilter;
import ph.quickdish.api.common.web.RateLimitProperties;

/**
 * Stateless API security. Staff requests carry {@code Authorization: Bearer <access token>}, verified
 * by {@link JwtService}; there are no sessions, cookies, form login or CSRF state (the browser never
 * talks to this API directly, only the Next.js BFF does). Everything is denied unless a rule below
 * allows it, so a new endpoint is private by default. Role checks belong on each endpoint or service
 * method ({@code @PreAuthorize("hasRole('ADMIN')")}); {@code ADMIN} does not imply {@code KITCHEN}.
 *
 * <p>Failures in the chain are rendered by {@link ProblemAuthenticationHandlers}; failures raised by
 * method security inside controllers are rendered by {@code ApiProblemHandler}. Neither can become a 500.
 *
 * <p>A verified token is not the last word: {@link StaffAccountStateFilter} also checks that the account behind
 * it is still active and still holds the roles it was signed with, so a deactivation or a role change takes
 * effect on the member's next request instead of when their fifteen-minute token expires.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
@EnableConfigurationProperties(RateLimitProperties.class)
class SecurityConfiguration {
    private static final String ROLE_PREFIX = "ROLE_";

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    JwtDecoder jwtDecoder(JwtService jwtService) {
        return jwtService.decoder();
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, JwtDecoder jwtDecoder, Environment environment,
            RateLimitProperties rateLimitProperties, ClientIpResolver clientIps, Clock clock,
            QuickDishMetrics metrics, StaffAccessChecker staffAccess) throws Exception {
        ProblemAuthenticationHandlers problems = new ProblemAuthenticationHandlers();
        http
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems))
                .authorizeHttpRequests(requests -> {
                    if (environment.matchesProfiles("local-e2e")
                            && !environment.matchesProfiles("prod", "production")) {
                        requests.requestMatchers(HttpMethod.POST, "/api/test/v1/payments/*/complete",
                                "/api/test/v1/refunds/*/complete").permitAll();
                    }
                    requests
                        // Guarded by OperatorKeyFilter, which runs before this chain.
                        .requestMatchers("/api/internal/**").permitAll()
                        // The credential routes are open for the same reason sign-in is: the caller proves itself
                        // with the body (a password, a refresh token, or a single-use link), not with a session.
                        // They sit under /api/staff/v1/auth so the rate limiter puts them in the tightest budget.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/auth/signup", "/api/staff/v1/auth/login",
                                "/api/staff/v1/auth/refresh", "/api/staff/v1/auth/logout",
                                "/api/staff/v1/auth/invitation/accept", "/api/staff/v1/auth/password-reset",
                                "/api/staff/v1/auth/password-reset/confirm").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/prometheus").permitAll()
                        // The table routes: the table menu and its product images, both addressed by the
                        // table's scene token. Nothing else under /api/public is open except the order status below, and every other method on
                        // these paths still needs a token. The controller and PublicRateLimitFilter guard the scene.
                        .requestMatchers(HttpMethod.GET, "/api/public/v1/tables/*/menu",
                                "/api/public/v1/tables/*/product-images/*").permitAll()
                        // The customer's order status: exactly one path segment (the order's public id), GET only. It
                        // is still useless without the order's X-Order-Token, which the controller checks.
                        .requestMatchers(HttpMethod.GET, "/api/public/v1/orders/*").permitAll()
                        // The customer's receipt for that same order, guarded by the same X-Order-Token: the
                        // controller checks it and answers one 404 for every way of not holding the order.
                        .requestMatchers(HttpMethod.GET, "/api/public/v1/orders/*/receipt").permitAll()
                        // A customer holding the order token may start payment after claim verification.
                        .requestMatchers(HttpMethod.POST, "/api/public/v1/orders/*/payment").permitAll()
                        // The advisory cart quote at a table: exactly one path segment (the scene token) under
                        // /tables, POST only. It creates nothing, the body can carry no price, and the controller
                        // guards the scene like the menu and checkout routes.
                        .requestMatchers(HttpMethod.POST, "/api/public/v1/tables/*/quote").permitAll()
                        // Starting a checkout at a table: exactly one path segment (the scene token) under /tables, POST only.
                        // The controller resolves the scene (non-disclosing 404, rate limited) and the body can carry no price.
                        .requestMatchers(HttpMethod.POST, "/api/public/v1/tables/*/checkout").permitAll()
                        // The table tab. Opening or joining one and placing a round are addressed by the chair's
                        // scene token, exactly as checkout is; everything else is addressed by the tab's public id
                        // and is useless without the X-Tab-Token the opening call returned, which the controllers
                        // check and answer one non-disclosing 404 for every way of not holding.
                        .requestMatchers(HttpMethod.POST, "/api/public/v1/tables/*/tab",
                                "/api/public/v1/tables/*/rounds").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/public/v1/tabs/*",
                                "/api/public/v1/tabs/*/shares/*/receipt").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/public/v1/tabs/*/splits",
                                "/api/public/v1/tabs/*/splits/*/cancel",
                                "/api/public/v1/tabs/*/shares/*/payment").permitAll()
                        // PayMongo's webhooks: exactly these two POST routes, one per environment. PayMongo sends no bearer
                        // token; the controller verifies the Paymongo-Signature HMAC with the restaurant's own webhook secret
                        // before it stores anything, and answers every unverifiable request with one 401.
                        .requestMatchers(HttpMethod.POST, "/api/webhooks/paymongo/test",
                                "/api/webhooks/paymongo/live").permitAll()
                        // Promotion lifecycle management is restricted to restaurant administrators.
                        .requestMatchers("/api/staff/v1/promotions/**").hasRole("ADMIN")
                        // Table and QR management is for restaurant administrators; the controller and service repeat the check.
                        .requestMatchers("/api/staff/v1/tables/**").hasRole("ADMIN")
                        // Staff catalog management is for restaurant administrators; the controllers and services repeat the check.
                        .requestMatchers("/api/staff/v1/categories/**", "/api/staff/v1/products/**",
                                "/api/staff/v1/product-images/**").hasRole("ADMIN")
                        // Cancelling an order and refunding its payment move money, which is financial
                        // administration. These two matchers must stay ABOVE the orders rule below: the first
                        // matching rule wins, so a more specific matcher placed after a broader one is dead
                        // configuration that would silently grant kitchen staff the right to refund.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/orders/*/cancel",
                                "/api/staff/v1/orders/*/refunds").hasRole("ADMIN")
                        // A receipt carries the restaurant's tax identity and the claim holder's name, which is
                        // the same class of data. Administrators only, and these two matchers must also stay
                        // ABOVE the orders rule below for the same reason the two above it must.
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/orders/*/receipt").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/orders/*/receipt/prints")
                        .hasRole("ADMIN")
                        // The kitchen board, its transitions and live stream, and the staff order list and detail, are for
                        // kitchen staff and administrators; the controllers and services repeat the check.
                        .requestMatchers("/api/staff/v1/kitchen/**", "/api/staff/v1/orders/**")
                        .hasAnyRole("ADMIN", "KITCHEN")
                        // A tab is the table's bill: closing it, moving it, voiding or refunding a share, and the
                        // staff copy of a share's receipt, which carries the restaurant's tax identity and the
                        // claim holder's name. Administrators only; the controller repeats the check, which is
                        // what guards the share receipt, the one route with no service-level check behind it.
                        .requestMatchers("/api/staff/v1/tabs/**").hasRole("ADMIN")
                        // Statutory claim evidence and decisions are financial administration for restaurant admins.
                        .requestMatchers("/api/staff/v1/discount-claims/**").hasRole("ADMIN")
                        // The staff payment list is for restaurant administrators; the controller and service repeat the check.
                        .requestMatchers("/api/staff/v1/payments/**").hasRole("ADMIN")
                        // A restaurant's own settings include its payment configuration, so they are financial
                        // administration for restaurant admins; the controller and service repeat the check.
                        .requestMatchers("/api/staff/v1/settings/**").hasRole("ADMIN")
                        // A restaurant's own team: who may open what, and whose access is removed. Administrators
                        // only; the controller and service repeat the check.
                        .requestMatchers("/api/staff/v1/staff/**").hasRole("ADMIN")
                        .anyRequest().authenticated();
                })
                .oauth2ResourceServer(resource -> resource
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems)
                        .jwt(jwt -> jwt.decoder(jwtDecoder).jwtAuthenticationConverter(authenticationConverter())))
                .addFilterAfter(new TenantContextFilter(), BearerTokenAuthenticationFilter.class)
                // After the bearer filter so the staff budget can key on the verified token's claims, and still
                // before authorization so a request that would be refused is counted too.
                .addFilterAfter(new RateLimitFilter(rateLimitProperties, clientIps, clock, metrics),
                        BearerTokenAuthenticationFilter.class)
                // After the limiter, so a flood of requests carrying a revoked token spends the caller's budget
                // rather than the database's time, and still before authorization.
                .addFilterAfter(new StaffAccountStateFilter(staffAccess), RateLimitFilter.class);
        return http.build();
    }

    /** Maps the signed {@code roles} claim to {@code ROLE_*} authorities; nothing else grants access. */
    private static JwtAuthenticationConverter authenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(SecurityConfiguration::authorities);
        return converter;
    }

    private static Collection<GrantedAuthority> authorities(Jwt jwt) {
        List<String> roles = jwt.getClaimAsStringList(JwtService.CLAIM_ROLES);
        return roles == null
                ? List.of()
                : roles.stream().<GrantedAuthority>map(role -> new SimpleGrantedAuthority(ROLE_PREFIX + role)).toList();
    }
}
