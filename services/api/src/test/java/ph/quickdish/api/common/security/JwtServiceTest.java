package ph.quickdish.api.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import ph.quickdish.api.common.tenant.TenantId;

class JwtServiceTest {
    private static final String ISSUER = "quickdish-test";
    private static final String AUDIENCE = "quickdish-staff-test";
    private static final Instant NOW = Instant.parse("2030-01-01T10:00:00Z");

    private final byte[] keyBytes = randomBytes(32);
    private final String secret = Base64.getEncoder().encodeToString(keyBytes);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final JwtService service = new JwtService(secret, ISSUER, AUDIENCE, clock);
    private final UUID userId = UUID.randomUUID();
    private final TenantId tenantId = new TenantId(UUID.randomUUID());

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }

    @Test
    void startupRejectsAMissingMalformedShortOrLowEntropySecretWithoutEchoingIt() {
        String shortSecret = Base64.getEncoder().encodeToString(randomBytes(24));
        String repeated = Base64.getEncoder().encodeToString(new byte[32]);
        String notBase64 = "this is not base64 !!! this is not base64 !!!";
        for (String bad : new String[] {null, "", "   ", shortSecret, repeated, notBase64}) {
            assertThatThrownBy(() -> new JwtService(bad, ISSUER, AUDIENCE, clock))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("QUICKDISH_JWT_SECRET")
                    .satisfies(error -> {
                        if (bad != null && !bad.isBlank()) {
                            assertThat(error.getMessage()).doesNotContain(bad);
                        }
                    });
        }
    }

    @Test
    void theApplicationFailsToStartWithoutAUsableSecretFromConfiguration() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean(Clock.class, Clock::systemUTC)
                .withUserConfiguration(JwtService.class);

        runner.run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("quickdish.security.jwt.secret=c2hvcnQ=").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("quickdish.security.jwt.secret=" + secret)
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(JwtService.class));
    }

    @Test
    void issuesA15MinuteSignedTokenCarryingUserTenantAndRoles() {
        JwtService.AccessToken token = service.issue(userId, tenantId, List.of("KITCHEN", "ADMIN"));

        Jwt jwt = service.decoder().decode(token.value());
        assertThat(jwt.getSubject()).isEqualTo(userId.toString());
        assertThat(jwt.getClaimAsString(JwtService.CLAIM_RESTAURANT_ID)).isEqualTo(tenantId.value().toString());
        assertThat(jwt.getClaimAsStringList(JwtService.CLAIM_ROLES)).containsExactlyInAnyOrder("ADMIN", "KITCHEN");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo(ISSUER);
        assertThat(jwt.getAudience()).containsExactly(AUDIENCE);
        assertThat(jwt.getIssuedAt()).isEqualTo(NOW);
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(15));
        assertThat(jwt.getId()).isNotBlank();
        assertThat(token.expiresInSeconds()).isEqualTo(900);
        assertThat(token.toString()).doesNotContain(token.value());
    }

    @Test
    void decoderRejectsExpiredTokens() {
        JwtService past = new JwtService(secret, ISSUER, AUDIENCE, Clock.fixed(NOW.minus(Duration.ofMinutes(16)), ZoneOffset.UTC));
        String expired = past.issue(userId, tenantId, List.of("ADMIN")).value();

        assertThatThrownBy(() -> service.decoder().decode(expired)).isInstanceOf(JwtException.class);
    }

    @Test
    void decoderRejectsTokensForAnotherKeyIssuerOrAudience() {
        JwtService otherKey = new JwtService(
                Base64.getEncoder().encodeToString(randomBytes(32)), ISSUER, AUDIENCE, clock);
        JwtService otherIssuer = new JwtService(secret, "someone-else", AUDIENCE, clock);
        JwtService otherAudience = new JwtService(secret, ISSUER, "another-audience", clock);

        for (JwtService foreign : new JwtService[] {otherKey, otherIssuer, otherAudience}) {
            String token = foreign.issue(userId, tenantId, List.of("ADMIN")).value();
            assertThatThrownBy(() -> service.decoder().decode(token)).isInstanceOf(JwtException.class);
        }
    }

    @Test
    void decoderRejectsATamperedPayload() {
        String token = service.issue(userId, tenantId, List.of("KITCHEN")).value();
        String[] parts = token.split("\\.");
        String forgedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString((
                "{\"sub\":\"%s\",\"restaurant_id\":\"%s\",\"roles\":[\"ADMIN\"],\"iss\":\"%s\",\"aud\":[\"%s\"],"
                        .formatted(userId, UUID.randomUUID(), ISSUER, AUDIENCE)
                        + "\"iat\":%d,\"exp\":%d}".formatted(NOW.getEpochSecond(), NOW.getEpochSecond() + 900))
                .getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.decoder().decode(parts[0] + "." + forgedPayload + "." + parts[2]))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void decoderRejectsTokensWithoutExpiryOrWithMalformedClaims() {
        JwtDecoder decoder = service.decoder();
        assertThatThrownBy(() -> decoder.decode(signed(base().build()))).isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(signed(base().expiresAt(NOW.plusSeconds(60))
                .claim(JwtService.CLAIM_RESTAURANT_ID, "not-a-uuid").build()))).isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(signed(base().expiresAt(NOW.plusSeconds(60))
                .claim(JwtService.CLAIM_ROLES, List.of()).build()))).isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(signed(base().expiresAt(NOW.plusSeconds(60))
                .claim(JwtService.CLAIM_ROLES, List.of("SUPER_ADMIN")).build()))).isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(signed(base().expiresAt(NOW.plusSeconds(60))
                .subject("not-a-uuid").build()))).isInstanceOf(JwtException.class);
        // The well-formed control case passes, so the failures above are due to the single defect each.
        assertThat(decoder.decode(signed(base().expiresAt(NOW.plusSeconds(60)).build()))).isNotNull();
    }

    private JwtClaimsSet.Builder base() {
        return JwtClaimsSet.builder()
                .issuer(ISSUER)
                .audience(List.of(AUDIENCE))
                .subject(userId.toString())
                .issuedAt(NOW)
                .id(UUID.randomUUID().toString())
                .claim(JwtService.CLAIM_RESTAURANT_ID, tenantId.value().toString())
                .claim(JwtService.CLAIM_ROLES, List.of("ADMIN"));
    }

    /** Signs arbitrary claims with the real key, so only the claim defect can cause a rejection. */
    private String signed(JwtClaimsSet claims) {
        NimbusJwtEncoder encoder = new NimbusJwtEncoder(new ImmutableSecret<>(new SecretKeySpec(keyBytes, "HmacSHA256")));
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
