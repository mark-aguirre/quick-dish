package ph.quickdish.api.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.common.web.TooManyRequestsException;
import ph.quickdish.api.tenant.ProvisionRestaurantCommand;
import ph.quickdish.api.tenant.ProvisionedRestaurant;
import ph.quickdish.api.tenant.RestaurantDirectory;
import ph.quickdish.api.tenant.RestaurantProvisioningService;

/**
 * Staff sign-in, refresh-token rotation and sign-out.
 *
 * <p>Every operation first resolves the restaurant from its slug, then works only inside that
 * restaurant: users and refresh tokens are looked up by restaurant id (never by token hash alone). Refresh
 * tokens are 256-bit random values; only their SHA-256 digest is stored. Each refresh consumes the presented
 * token and issues the next one in the same family; presenting an already-used or revoked token revokes the
 * whole family. The BFF must therefore not send two refreshes of the same token in parallel.
 *
 * <p>Failures a caller could use to probe accounts (unknown restaurant, unknown email, wrong password,
 * disabled user, inactive restaurant) all produce the same 401. Neither the passwords nor any token is logged.
 */
@Service
public class StaffAuthService {
    static final Duration REFRESH_TOKEN_TTL = Duration.ofDays(30);
    static final String INVALID_CREDENTIALS = "Invalid restaurant, email, or password.";
    static final String INVALID_REFRESH_TOKEN = "The refresh token is invalid or expired.";
    private static final Logger LOG = LoggerFactory.getLogger(StaffAuthService.class);
    private static final int REFRESH_TOKEN_BYTES = 32;
    /** 32 random bytes as unpadded Base64url. */
    private static final Pattern REFRESH_TOKEN_FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final StaffAccountService accounts;
    private final StaffUserRepository users;
    private final StaffRefreshTokenRepository refreshTokens;
    private final RestaurantDirectory restaurants;
    private final RestaurantProvisioningService provisioning;
    private final JwtService jwt;
    private final LoginThrottle throttle;
    private final SignupThrottle signupThrottle;
    private final TerminalUnlockService terminals;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    StaffAuthService(StaffAccountService accounts, StaffUserRepository users,
            StaffRefreshTokenRepository refreshTokens, RestaurantDirectory restaurants,
            RestaurantProvisioningService provisioning, JwtService jwt, LoginThrottle throttle,
            SignupThrottle signupThrottle, TerminalUnlockService terminals, TransactionTemplate transactions,
            Clock clock) {
        this.accounts = accounts;
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.restaurants = restaurants;
        this.provisioning = provisioning;
        this.jwt = jwt;
        this.throttle = throttle;
        this.signupThrottle = signupThrottle;
        this.terminals = terminals;
        this.transactions = transactions;
        this.clock = clock;
    }

    /**
     * Creates a restaurant and its first administrator, then starts that administrator's session.
     * Replaying the same idempotency key returns the existing account with a fresh session.
     */
    public StaffSession signup(String idempotencyKey, String restaurantSlug, String restaurantName,
            String email, String displayName, String password, String clientIp) {
        signupThrottle.checkAndRecord(clientIp);
        ProvisionedRestaurant restaurant = provisioning.provision(new ProvisionRestaurantCommand(
                idempotencyKey, restaurantSlug, restaurantName, email, displayName, password));
        if (!restaurant.active()) {
            throw new ApiProblemException(HttpStatus.CONFLICT, "The restaurant account is unavailable.");
        }
        return Objects.requireNonNull(transactions.execute(status ->
                startSession(new TenantId(restaurant.id()), restaurant.admin(), UUID.randomUUID())));
    }

    /**
     * Signs a staff member in.
     *
     * @param clientIp the trusted client address; part of the throttle key
     * @throws TooManyRequestsException after five failures for the same address, restaurant and email in 15 minutes
     * @throws ApiProblemException 401 when the restaurant, email or password is wrong, or the account is disabled
     */
    public StaffSession login(String restaurantSlug, String email, String password, String clientIp) {
        String slug = restaurants.normalizeSlug(restaurantSlug);
        String normalizedEmail = StaffUser.normalizeEmail(email);
        String throttleKey = LoginThrottle.key(clientIp, slug, normalizedEmail);
        Optional<Duration> blocked = throttle.blockedFor(throttleKey);
        if (blocked.isPresent()) {
            LOG.warn("Staff login throttled clientIp={}", clientIp);
            throw new TooManyRequestsException("Too many failed sign-in attempts. Try again later.",
                    blocked.get().toSeconds() + 1);
        }
        Optional<StaffSession> session = authenticate(slug, normalizedEmail, password);
        if (session.isEmpty()) {
            throttle.recordFailure(throttleKey);
            LOG.info("Staff login rejected clientIp={}", clientIp);
            throw new ApiProblemException(HttpStatus.UNAUTHORIZED, INVALID_CREDENTIALS);
        }
        throttle.reset(throttleKey);
        return session.get();
    }

    /**
     * Exchanges a refresh token for a new session, consuming the presented token.
     *
     * @throws ApiProblemException 401 when the token is unknown for that restaurant, expired, already used,
     *         revoked, or its user or restaurant is no longer active. Reuse revokes the whole family.
     */
    public StaffSession refresh(String restaurantSlug, String refreshToken) {
        Optional<TenantId> tenant = restaurants.findActiveTenantBySlug(restaurantSlug);
        if (tenant.isEmpty() || !wellFormed(refreshToken)) {
            throw new ApiProblemException(HttpStatus.UNAUTHORIZED, INVALID_REFRESH_TOKEN);
        }
        byte[] hash = sha256(refreshToken);
        // The transaction commits a family revocation too, so rejection is decided after it returns.
        Optional<StaffSession> session = transactions.execute(status -> rotate(tenant.get(), hash));
        return session.orElseThrow(() -> new ApiProblemException(HttpStatus.UNAUTHORIZED, INVALID_REFRESH_TOKEN));
    }

    /**
     * Reopens a locked terminal for the member this request's session already names, by their PIN or badge code.
     *
     * <p>It is the opposite of {@link #logout}: nothing is revoked, nothing is reissued and no token changes
     * hands. The answer is the profile the session already held, with the same roles, which is why locking a
     * screen between customers no longer has to end a shift's session.
     *
     * @throws ApiProblemException 401 for a wrong code, a member with no code set and a member whose account is
     *         gone, all of them the same refusal
     * @throws TooManyRequestsException while a lockout from earlier wrong codes is still running
     */
    public StaffProfile unlockTerminal(UUID clientRequestId, String code) {
        return terminals.unlock(clientRequestId, code);
    }

    /**
     * Ends a session by revoking the token's whole family. Always succeeds from the caller's point of view, so
     * it cannot be used to test whether a token exists.
     */
    public void logout(String restaurantSlug, String refreshToken) {
        Optional<TenantId> tenant = restaurants.findActiveTenantBySlug(restaurantSlug);
        if (tenant.isEmpty() || !wellFormed(refreshToken)) {
            return;
        }
        byte[] hash = sha256(refreshToken);
        transactions.executeWithoutResult(status ->
                refreshTokens.findByRestaurantIdAndTokenHash(tenant.get().value(), hash).ifPresent(token ->
                        refreshTokens.revokeFamilyByRestaurantId(tenant.get().value(), token.getFamilyId(),
                                clock.instant())));
    }

    private Optional<StaffSession> authenticate(String slug, String normalizedEmail, String password) {
        if (!isAscii(slug) || !isAscii(normalizedEmail)) {
            return Optional.empty();
        }
        Optional<TenantId> tenant = restaurants.findActiveTenantBySlug(slug);
        if (tenant.isEmpty()) {
            return Optional.empty();
        }
        Optional<StaffAccount> account = accounts.verifyPassword(tenant.get(), normalizedEmail, password);
        if (account.isEmpty()) {
            return Optional.empty();
        }
        StaffSession session = transactions.execute(status ->
                startSession(tenant.get(), account.get(), UUID.randomUUID()));
        LOG.info("Staff login succeeded");
        return Optional.ofNullable(session);
    }

    private Optional<StaffSession> rotate(TenantId tenant, byte[] hash) {
        Instant now = clock.instant();
        Optional<StaffRefreshToken> found = refreshTokens.findByRestaurantIdAndTokenHash(tenant.value(), hash);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        StaffRefreshToken token = found.get();
        if (token.isUsed() || token.isRevoked()) {
            refreshTokens.revokeFamilyByRestaurantId(tenant.value(), token.getFamilyId(), now);
            LOG.warn("Refresh token reuse detected; session family revoked");
            return Optional.empty();
        }
        if (token.isExpired(now)) {
            return Optional.empty();
        }
        Optional<StaffUser> user = users.findByIdAndRestaurantId(token.getUserId(), tenant.value());
        if (user.isEmpty() || !user.get().isActive()) {
            refreshTokens.revokeFamilyByRestaurantId(tenant.value(), token.getFamilyId(), now);
            LOG.info("Refresh rejected for an inactive or missing user; session family revoked");
            return Optional.empty();
        }
        token.markUsed(now);
        refreshTokens.save(token);
        return Optional.of(startSession(tenant, StaffAccount.from(user.get()), token.getFamilyId()));
    }

    /** Persists the next refresh token of the family and signs the access token. Runs in the caller's transaction. */
    private StaffSession startSession(TenantId tenant, StaffAccount account, UUID familyId) {
        String refreshToken = newRefreshToken();
        refreshTokens.save(StaffRefreshToken.issue(tenant, account.id(), familyId, sha256(refreshToken),
                clock.instant(), REFRESH_TOKEN_TTL));
        JwtService.AccessToken access = jwt.issue(account.id(), tenant, account.roles());
        StaffProfile profile = new StaffProfile(
                account.id(), tenant.value(), account.email(), account.displayName(), sorted(account.roles()));
        return new StaffSession(access.value(), refreshToken, access.expiresInSeconds(), profile);
    }

    private String newRefreshToken() {
        byte[] bytes = new byte[REFRESH_TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean wellFormed(String refreshToken) {
        return refreshToken != null && REFRESH_TOKEN_FORMAT.matcher(refreshToken).matches();
    }

    private static boolean isAscii(String value) {
        return value.chars().allMatch(c -> c < 0x80);
    }

    private static List<String> sorted(List<String> roles) {
        return roles.stream().sorted().toList();
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
