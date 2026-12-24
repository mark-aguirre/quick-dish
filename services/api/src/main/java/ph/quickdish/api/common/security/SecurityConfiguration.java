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
import ph.quickdish.api.identity.StaffPermission;
import ph.quickdish.api.identity.StaffPermissions;

/**
 * Stateless API security. Staff requests carry {@code Authorization: Bearer <access token>}, verified
 * by {@link JwtService}; there are no sessions, cookies, form login or CSRF state (the browser never
 * talks to this API directly, only the Next.js BFF does). Everything is denied unless a rule below
 * allows it, so a new endpoint is private by default.
 *
 * <p>Access is decided by permission, not by role: {@link StaffPermissions} is the one matrix, this chain and
 * every {@code @PreAuthorize} name a {@code PERM_*} authority, and no role implies another. An act a role may
 * perform only with a manager standing there is admitted here as {@code PERM_X_VIA_OVERRIDE} so the service can
 * answer {@code override-required} and the console can prompt; a rule that refused the request in the filter chain
 * could never open that dialog.
 *
 * <p>Failures in the chain are rendered by {@link ProblemAuthenticationHandlers}; failures raised by
 * method security inside controllers are rendered by {@code ApiProblemHandler}. Neither can become a 500.
 *
 * <p>A verified token is not the last word: {@link StaffAccountStateFilter} also checks that the account behind
 * it is still active and still holds the roles it was signed with, so a deactivation or a role change takes
 * effect on the member's next request instead of when their fifteen-minute token expires. {@link DemoReadOnlyFilter}
 * then refuses every unsafe HTTP method for a public demo session, by method rather than by route, so a write
 * endpoint added without its own rule here is still refused for a demo visitor.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
@EnableConfigurationProperties(RateLimitProperties.class)
class SecurityConfiguration {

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
                        // Every staff rule below names a permission, never a role. Order is load-bearing: the
                        // first matching rule wins, so each method- or sub-path-specific rule stands above the
                        // prefix rule it narrows, and a specific matcher placed after a broader one would be dead
                        // configuration that silently widens access.
                        //
                        // Asking a manager to authorise one act is open to any signed-in member: the service
                        // judges the manager's credentials, status and permissions, and a cashier who could not
                        // reach this route could never be approved for anything.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/overrides").authenticated()
                        // Reopening a locked terminal. It sits under /auth so the tightest rate-limit budget
                        // covers it, but unlike every other route there it needs a session: the lock kept one,
                        // and the code only proves the member it already names is still at the terminal.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/auth/unlock")
                        .hasAuthority(perm(StaffPermission.TERMINAL_UNLOCK))
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/audit-events")
                        .hasAuthority(perm(StaffPermission.AUDIT_READ))
                        // The Data Privacy Act program. The register and the notice preview are the same
                        // administrator's work, so they share DSR_HANDLE; publishing the notice is the one act
                        // that changes what every diner is shown, so it is PRIVACY_WRITE, and that specific rule
                        // stands above the prefix rules it narrows. The access pack needs CLAIM_EVIDENCE_READ as
                        // well, which no matcher can express over one sub-path alone: the service and the
                        // controller carry it as @PreAuthorize, so the two permissions are checked together where
                        // the decrypted name is actually produced.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/privacy/notice/publish")
                        .hasAuthority(perm(StaffPermission.PRIVACY_WRITE))
                        .requestMatchers("/api/staff/v1/privacy/requests/**")
                        .hasAuthority(perm(StaffPermission.DSR_HANDLE))
                        .requestMatchers("/api/staff/v1/privacy/**")
                        .hasAuthority(perm(StaffPermission.DSR_HANDLE))
                        // The drawer and the business day. Opening a shift, closing it and taking an X-read are
                        // counter work; moving cash into or out of the drawer is the sensitive one, so it admits
                        // the override form for the same reason a cash void does — without it the filter chain
                        // would refuse a cashier before the service could answer override-required, and the
                        // manager prompt could never open. Approving a recorded variance and everything about a
                        // Z-read belong to the owner and the shift lead: a cashier closes a drawer, a manager
                        // closes a day. Each specific rule stands above the prefix rule it narrows.
                        // Which drawers exist. Everyone who opens a shift reads them, to choose one; adding,
                        // renaming and retiring one changes where money is attributed, so the counter does not
                        // hold it and no override reaches it.
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/registers")
                        .hasAuthority(perm(StaffPermission.REGISTER_READ))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/registers")
                        .hasAuthority(perm(StaffPermission.REGISTER_WRITE))
                        // The printers a drawer has, and the documents sent to them. Everyone at the counter
                        // reads the pairings, because the receipt path has to know whether a device is there at
                        // all; pairing one is floor configuration. Queueing admits both printing permissions —
                        // the service holds the one the chosen kind actually needs, a receipt copy being the act
                        // an auditor asks about and a ticket being kitchen work. Reporting an outcome produces no
                        // document and takes no money, so it is held wherever printing is.
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/registers/*/printers")
                        .hasAuthority(perm(StaffPermission.PRINTER_READ))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/registers/*/printers")
                        .hasAuthority(perm(StaffPermission.PRINTER_WRITE))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/print-jobs/*/retry")
                        .hasAuthority(perm(StaffPermission.PRINT_JOB_RETRY))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/print-jobs/*/result")
                        .hasAuthority(perm(StaffPermission.PRINTER_READ))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/print-jobs")
                        .hasAnyAuthority(perm(StaffPermission.RECEIPT_REPRINT),
                                perm(StaffPermission.KITCHEN_BOARD))
                        // Trading for cash while the network is down. Loading the stored catalog and replaying
                        // what a terminal queued are counter work, because the counter is who is standing at the
                        // till when the line drops. Deciding what happens to an act the server refused is a
                        // correction rather than a sale, so it belongs to the owner and the shift lead.
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/offline/conflicts")
                        .hasAuthority(perm(StaffPermission.OFFLINE_RESOLVE))
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/offline/catalog-snapshot")
                        .hasAuthority(perm(StaffPermission.OFFLINE_OPERATE))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/offline/commands")
                        .hasAuthority(perm(StaffPermission.OFFLINE_OPERATE))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/shifts")
                        .hasAuthority(perm(StaffPermission.SHIFT_OPEN))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/shifts/*/close")
                        .hasAuthority(perm(StaffPermission.SHIFT_CLOSE))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/shifts/*/x-reads")
                        .hasAuthority(perm(StaffPermission.SHIFT_READ_X))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/shifts/*/cash-movements")
                        .hasAnyAuthority(perm(StaffPermission.CASH_DRAWER_ADJUST),
                                viaOverride(StaffPermission.CASH_DRAWER_ADJUST))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/shifts/*/variance-approval")
                        .hasAuthority(perm(StaffPermission.CASH_VARIANCE_APPROVE))
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/shifts/**")
                        .hasAuthority(perm(StaffPermission.SHIFT_READ_X))
                        .requestMatchers("/api/staff/v1/z-reads/**")
                        .hasAuthority(perm(StaffPermission.SHIFT_READ_Z))
                        .requestMatchers("/api/staff/v1/z-reads")
                        .hasAuthority(perm(StaffPermission.SHIFT_READ_Z))
                        // Promotions: the owner writes them, the shift lead reads them.
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/promotions/**")
                        .hasAuthority(perm(StaffPermission.PROMOTION_READ))
                        .requestMatchers("/api/staff/v1/promotions/**")
                        .hasAuthority(perm(StaffPermission.PROMOTION_WRITE))
                        // Regenerating a table's or chair's QR token invalidates every printed code at that seat,
                        // so it is its own permission above the table rules it narrows.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/tables/*/regenerate-token",
                                "/api/staff/v1/tables/*/chairs/*/regenerate-token")
                        .hasAuthority(perm(StaffPermission.TABLE_TOKEN_REGENERATE))
                        // A chair's live scene URL and its printed QR are an ordering credential, not a table
                        // read: the public ordering API is open to whoever holds a scene token, so a role that
                        // can read the code can place diner orders in that restaurant. They are their own
                        // permission above the table-read rule they narrow, which is what keeps the read-only
                        // demo visitor out of the public write path.
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/tables/*/qr.svg",
                                "/api/staff/v1/tables/*/chairs/*/qr.svg",
                                "/api/staff/v1/tables/*/chairs/*/ordering-link")
                        .hasAuthority(perm(StaffPermission.TABLE_SCENE_READ))
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/tables/**")
                        .hasAuthority(perm(StaffPermission.TABLE_READ))
                        .requestMatchers("/api/staff/v1/tables/**").hasAuthority(perm(StaffPermission.TABLE_WRITE))
                        // Taking an item off the menu for the night is the counter-and-floor decision the kitchen
                        // phones in; it is not a menu edit, so it sits above the catalog rules.
                        .requestMatchers(HttpMethod.PATCH, "/api/staff/v1/products/*/availability")
                        .hasAuthority(perm(StaffPermission.CATALOG_AVAILABILITY_WRITE))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/products/*/availability",
                                "/api/staff/v1/products/*/restock")
                        .hasAuthority(perm(StaffPermission.CATALOG_AVAILABILITY_WRITE))
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/categories/**",
                                "/api/staff/v1/products/**", "/api/staff/v1/product-images/**")
                        .hasAuthority(perm(StaffPermission.CATALOG_READ))
                        .requestMatchers("/api/staff/v1/categories/**", "/api/staff/v1/products/**",
                                "/api/staff/v1/product-images/**")
                        .hasAuthority(perm(StaffPermission.CATALOG_WRITE))
                        // Cancelling an order and refunding its payment move money. No matcher can read an
                        // order's payment state, so the cancel rule admits either cancel permission and the
                        // override form of the paid one, and RefundService decides which the order actually
                        // needs. The refund rule admits the override form for the same reason: without it the
                        // filter chain would refuse a cashier before the service could answer override-required,
                        // and the manager prompt could never open.
                        // Both also admit the cash-void authorities, because giving cash back out of the drawer
                        // is its own permission and no matcher can read a payment's provider: RefundService
                        // decides which the payment in hand actually needs.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/orders/*/cancel")
                        .hasAnyAuthority(perm(StaffPermission.ORDER_CANCEL_UNPAID),
                                perm(StaffPermission.ORDER_CANCEL_PAID),
                                viaOverride(StaffPermission.ORDER_CANCEL_PAID),
                                perm(StaffPermission.PAYMENT_CASH_VOID),
                                viaOverride(StaffPermission.PAYMENT_CASH_VOID))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/orders/*/refunds")
                        .hasAnyAuthority(perm(StaffPermission.ORDER_REFUND),
                                viaOverride(StaffPermission.ORDER_REFUND),
                                perm(StaffPermission.PAYMENT_CASH_VOID),
                                viaOverride(StaffPermission.PAYMENT_CASH_VOID))
                        // Entering an order at the counter and taking cash for one are the two halves of a
                        // counter sale, and each is its own permission above the order-read rule they narrow.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/orders")
                        .hasAuthority(perm(StaffPermission.ORDER_CREATE))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/orders/*/cash-payment")
                        .hasAuthority(perm(StaffPermission.PAYMENT_CASH_COLLECT))
                        // A receipt carries the restaurant's tax identity and the claim holder's name; reprinting
                        // one is the act an auditor asks about, so it is a permission of its own.
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/orders/*/receipt")
                        .hasAuthority(perm(StaffPermission.RECEIPT_READ))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/orders/*/receipt/prints")
                        .hasAuthority(perm(StaffPermission.RECEIPT_REPRINT))
                        // The board, its transitions and its live stream. Stations are read by anyone who works
                        // the board and written by the people who lay the kitchen out.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/kitchen/stations/**")
                        .hasAuthority(perm(StaffPermission.KITCHEN_STATION_WRITE))
                        .requestMatchers(HttpMethod.PUT, "/api/staff/v1/kitchen/stations/**")
                        .hasAuthority(perm(StaffPermission.KITCHEN_STATION_WRITE))
                        .requestMatchers(HttpMethod.DELETE, "/api/staff/v1/kitchen/stations/**")
                        .hasAuthority(perm(StaffPermission.KITCHEN_STATION_WRITE))
                        .requestMatchers("/api/staff/v1/kitchen/**")
                        .hasAuthority(perm(StaffPermission.KITCHEN_BOARD))
                        .requestMatchers("/api/staff/v1/orders/**").hasAuthority(perm(StaffPermission.ORDER_READ))
                        // A tab is the table's bill. Voiding or refunding a share unmakes money, so both admit
                        // the override form; closing and moving are counter work.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/tabs/*/shares/*/void")
                        .hasAnyAuthority(perm(StaffPermission.TAB_SHARE_VOID),
                                viaOverride(StaffPermission.TAB_SHARE_VOID))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/tabs/*/shares/*/refunds")
                        .hasAnyAuthority(perm(StaffPermission.TAB_SHARE_REFUND),
                                viaOverride(StaffPermission.TAB_SHARE_REFUND),
                                perm(StaffPermission.PAYMENT_CASH_VOID),
                                viaOverride(StaffPermission.PAYMENT_CASH_VOID))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/tabs/*/shares/*/cash-payment")
                        .hasAuthority(perm(StaffPermission.PAYMENT_CASH_COLLECT))
                        // Recording a print of a share's receipt, which is the same act on the same kind of row
                        // as an order's reprint and is held under the same permission. It stands above the
                        // share-receipt read it sits beside, because the read is a GET and this is a write.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/tabs/*/shares/*/receipt/prints")
                        .hasAuthority(perm(StaffPermission.RECEIPT_REPRINT))
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/tabs/*/shares/*/receipt")
                        .hasAuthority(perm(StaffPermission.RECEIPT_READ))
                        // Serving a table from the counter: open or join its tab, key a round on it, prepare its
                        // bill. A round is an order placed at a table, which is the act ORDER_CREATE already
                        // guards at the counter, so it is guarded by that one rather than by a second name.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/tabs")
                        .hasAuthority(perm(StaffPermission.TAB_OPEN))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/tabs/*/rounds")
                        .hasAuthority(perm(StaffPermission.ORDER_CREATE))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/tabs/*/splits")
                        .hasAuthority(perm(StaffPermission.TAB_SPLIT_CREATE))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/tabs/*/close")
                        .hasAuthority(perm(StaffPermission.TAB_CLOSE))
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/tabs/*/move")
                        .hasAuthority(perm(StaffPermission.TAB_MOVE))
                        .requestMatchers("/api/staff/v1/tabs/**").hasAuthority(perm(StaffPermission.TAB_READ))
                        // The cashier inspects the ID at the counter, so the decision is counter work; the
                        // decrypted holder name behind it is not, and the service masks it instead.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/discount-claims/*/verify",
                                "/api/staff/v1/discount-claims/*/reject")
                        .hasAuthority(perm(StaffPermission.DISCOUNT_CLAIM_DECIDE))
                        .requestMatchers("/api/staff/v1/discount-claims/**")
                        .hasAuthority(perm(StaffPermission.DISCOUNT_CLAIM_READ))
                        .requestMatchers("/api/staff/v1/payments/**")
                        .hasAuthority(perm(StaffPermission.PAYMENT_READ))
                        // Pausing ordering is a floor decision; everything else under settings is the owner's,
                        // and the tax identity and the payment credentials are checked again inside the body.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/settings/ordering/pause",
                                "/api/staff/v1/settings/ordering/resume")
                        .hasAuthority(perm(StaffPermission.ORDERING_PAUSE))
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/settings/**")
                        .hasAuthority(perm(StaffPermission.SETTINGS_READ))
                        .requestMatchers("/api/staff/v1/settings/**")
                        .hasAuthority(perm(StaffPermission.SETTINGS_WRITE))
                        // An export leaves the building, so it is a permission of its own above the report reads.
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/reports/*/export.csv")
                        .hasAuthority(perm(StaffPermission.REPORT_EXPORT))
                        .requestMatchers("/api/staff/v1/reports/**")
                        .hasAuthority(perm(StaffPermission.REPORT_READ))
                        // A restaurant's own team. Only an administrator changes access: a manager who could
                        // grant roles could grant themselves ADMIN, and the override layer would be decoration.
                        //
                        // Setting a terminal re-entry code is the exception, and stands above the rules it
                        // narrows: a member may set their own with no extra permission, because the code grants
                        // them nothing they do not already hold, and TerminalUnlockService requires STAFF_WRITE
                        // to set anybody else's. A matcher cannot read "their own", which is why this one only
                        // requires a session.
                        .requestMatchers(HttpMethod.POST, "/api/staff/v1/staff/*/terminal-pin").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/staff/v1/staff/**")
                        .hasAuthority(perm(StaffPermission.STAFF_READ))
                        .requestMatchers("/api/staff/v1/staff/**").hasAuthority(perm(StaffPermission.STAFF_WRITE))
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
                .addFilterAfter(new StaffAccountStateFilter(staffAccess), RateLimitFilter.class)
                // After the account check, so a demo refusal is only ever written for a token whose account is
                // still live, and still before authorization: the read-only rule is by HTTP method and needs no
                // route of its own, which is what makes a write endpoint added later refused on the day it is
                // written. This registration must stay after the StaffAccountStateFilter one above, which is
                // what puts that class in the order registry.
                .addFilterAfter(new DemoReadOnlyFilter(), StaffAccountStateFilter.class);
        return http.build();
    }

    /** Maps the signed {@code roles} claim to authorities; nothing else grants access. */
    private static JwtAuthenticationConverter authenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(SecurityConfiguration::authorities);
        return converter;
    }

    /**
     * Derives the request's authorities from the signed {@code roles} claim, in two families from the one matrix:
     * {@code ROLE_X} for each role, because {@link StaffAccountStateFilter} and {@code CurrentStaff} compare
     * roles; {@code PERM_Y} for every permission those roles hold outright; and {@code PERM_Y_VIA_OVERRIDE} for
     * every permission they may exercise only under a manager's grant. Both permission families come from
     * {@link StaffPermissions}, so they can never disagree, and a change to the matrix takes effect on deploy
     * without reissuing a single token.
     */
    private static Collection<GrantedAuthority> authorities(Jwt jwt) {
        List<String> roles = jwt.getClaimAsStringList(JwtService.CLAIM_ROLES);
        return roles == null
                ? List.of()
                : StaffPermissions.authoritiesFor(roles).stream()
                        .<GrantedAuthority>map(SimpleGrantedAuthority::new)
                        .toList();
    }

    private static String perm(StaffPermission permission) {
        return permission.authority();
    }

    private static String viaOverride(StaffPermission permission) {
        return permission.overrideAuthority();
    }
}
