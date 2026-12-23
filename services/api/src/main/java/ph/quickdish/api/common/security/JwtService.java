package ph.quickdish.api.common.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Service;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.identity.StaffRole;

/**
 * Issues and verifies staff access tokens: HS256-signed JWTs that live 15 minutes and carry the user
 * id ({@code sub}), the restaurant ({@code restaurant_id}) and the roles ({@code roles}).
 *
 * <p>The signing secret is {@code QUICKDISH_JWT_SECRET}: base64 of at least 32 random bytes
 * ({@code openssl rand -base64 32}). The service refuses to start with a missing, malformed, short or
 * obviously repetitive secret, and no message or log line ever repeats it. The decoder checks the
 * signature, expiry (which must be present), issuer, audience, and the shape of the claims the API
 * relies on, so a token minted for another audience or key is never accepted.
 */
@Service
public class JwtService {
    public static final String CLAIM_RESTAURANT_ID = "restaurant_id";
    public static final String CLAIM_ROLES = "roles";
    public static final Duration ACCESS_TOKEN_TTL = Duration.ofMinutes(15);

    static final int MIN_SECRET_BYTES = 32;
    private static final int MIN_DISTINCT_BYTES = 16;
    private static final String ENV_NAME = "QUICKDISH_JWT_SECRET";
    private static final Duration CLOCK_SKEW = Duration.ofSeconds(5);
    // The decoder refuses a token carrying an unknown role name. It is read from the StaffRole enum rather than
    // repeated as a literal list: a hand-kept copy drifted once already, and the symptom is the worst kind —
    // a token minted successfully and then refused on its holder's next request. The one remaining thing that
    // still has to change in the same commit as the enum is the staff_users.roles check constraint.
    private static final List<String> ALLOWED_ROLES =
            Stream.of(StaffRole.values()).map(StaffRole::name).toList();

    private final Clock clock;
    private final String issuer;
    private final String audience;
    private final JwtEncoder encoder;
    private final JwtDecoder decoder;

    public JwtService(
            @Value("${quickdish.security.jwt.secret:}") String secret,
            @Value("${quickdish.security.jwt.issuer:quickdish-api}") String issuer,
            @Value("${quickdish.security.jwt.audience:quickdish-staff}") String audience,
            Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.issuer = requireText(issuer, "issuer");
        this.audience = requireText(audience, "audience");
        SecretKey key = new SecretKeySpec(decodeSecret(secret), "HmacSHA256");
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        NimbusJwtDecoder nimbus = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        JwtTimestampValidator timestamps = new JwtTimestampValidator(CLOCK_SKEW);
        timestamps.setClock(clock);
        nimbus.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                requireExpiry(),
                timestamps,
                new JwtIssuerValidator(this.issuer),
                requireAudience(this.audience),
                requireWellFormedClaims()));
        this.decoder = nimbus;
    }

    /**
     * Mints an access token for an authenticated staff member.
     *
     * @param roles role names such as {@code ADMIN}; must not be empty
     */
    public AccessToken issue(UUID userId, TenantId tenantId, Collection<String> roles) {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(tenantId, "tenantId");
        List<String> sortedRoles = roles.stream().distinct().sorted().collect(Collectors.toList());
        if (sortedRoles.isEmpty()) {
            throw new IllegalArgumentException("At least one role is required");
        }
        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plus(ACCESS_TOKEN_TTL);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .audience(List.of(audience))
                .subject(userId.toString())
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString())
                .claim(CLAIM_RESTAURANT_ID, tenantId.value().toString())
                .claim(CLAIM_ROLES, sortedRoles)
                .build();
        String value = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
        return new AccessToken(value, expiresAt, ACCESS_TOKEN_TTL.toSeconds());
    }

    /** The decoder that authenticates bearer tokens. It is the only verifier of staff tokens. */
    public JwtDecoder decoder() {
        return decoder;
    }

    /** A signed access token. The value is a credential, so {@link #toString()} never prints it. */
    public record AccessToken(String value, Instant expiresAt, long expiresInSeconds) {
        @Override
        public String toString() {
            return "AccessToken[expiresAt=%s, value=<redacted>]".formatted(expiresAt);
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("JWT " + name + " must not be blank");
        }
        return value.strip();
    }

    private static byte[] decodeSecret(String secret) {
        String problem = ENV_NAME + " must be base64 of at least " + MIN_SECRET_BYTES
                + " random bytes (generate with: openssl rand -base64 32)";
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException(problem);
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(secret.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(problem);
        }
        long distinct = IntStream.range(0, bytes.length).map(i -> bytes[i]).distinct().count();
        if (bytes.length < MIN_SECRET_BYTES || distinct < MIN_DISTINCT_BYTES) {
            throw new IllegalArgumentException(problem);
        }
        return bytes;
    }

    private static OAuth2TokenValidator<Jwt> requireExpiry() {
        return jwt -> jwt.getExpiresAt() != null
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(invalid("The token has no expiry."));
    }

    private static OAuth2TokenValidator<Jwt> requireAudience(String expected) {
        return jwt -> jwt.getAudience() != null && jwt.getAudience().contains(expected)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(invalid("The token is for another audience."));
    }

    private static OAuth2TokenValidator<Jwt> requireWellFormedClaims() {
        return jwt -> isUuid(jwt.getClaimAsString(JwtClaimNames.SUB))
                && isUuid(jwt.getClaimAsString(CLAIM_RESTAURANT_ID))
                && hasRoles(jwt)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(invalid("The token claims are malformed."));
    }

    private static boolean hasRoles(Jwt jwt) {
        Object claim = jwt.getClaim(CLAIM_ROLES);
        return claim instanceof List<?> roles
                && !roles.isEmpty()
                && roles.stream().allMatch(role -> role instanceof String name && ALLOWED_ROLES.contains(name));
    }

    private static boolean isUuid(String value) {
        if (value == null) {
            return false;
        }
        try {
            UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static OAuth2Error invalid(String description) {
        return new OAuth2Error("invalid_token", description, null);
    }
}
