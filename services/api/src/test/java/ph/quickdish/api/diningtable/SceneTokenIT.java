package ph.quickdish.api.diningtable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.crypto.AssociatedData;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.crypto.CredentialCipher;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.crypto.CredentialCipherException;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.diningtable.HttpTestClient.Response;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.tenant.RestaurantDirectory;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class SceneTokenIT {

    private static final String TABLES = "/api/staff/v1/tables";
    private static final String SCENE_PATTERN = "[A-Za-z0-9_-]{32}";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JdbcClient jdbcClient;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private SceneTokenService scenes;
    @Autowired
    private CredentialCipher cipher;
    @Autowired
    private RestaurantDirectory restaurantDirectory;
    @Autowired
    private Clock clock;
    @Value("${quickdish.customer-base-url}")
    private String customerBaseUrl;
    @LocalServerPort
    private int port;

    private HttpTestClient api;
    private UUID casaId;
    private UUID azulId;
    private String casaAdmin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        api = new HttpTestClient(port);
        casaId = restaurant("casa-verde");
        azulId = restaurant("casa-azul");
        casaAdmin = token(casaId, "ADMIN");
    }

    // ------------------------------------------------------------------------------------ the token

    @Test
    void aTokenIs192RandomBitsAsBase64UrlWithoutPaddingExactly32Characters() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 500; i++) {
            SceneToken token = scenes.issue();
            assertThat(token.value()).hasSize(32).matches(SCENE_PATTERN).doesNotContain("=");
            assertThat(Base64.getUrlDecoder().decode(token.value())).hasSize(24);
            assertThat(token.hash()).isEqualTo(sha256(token.value()));
            seen.add(token.value());
        }
        assertThat(seen).hasSize(500);
    }

    @Test
    void aTokenNeverPrintsItsValue() {
        SceneToken token = scenes.issue();

        assertThat(token.toString()).doesNotContain(token.value());
    }

    @Test
    void successiveTokensShareNoStructureASequentialScannerCouldExploit() {
        String first = scenes.issue().value();
        String second = scenes.issue().value();

        assertThat(first.substring(0, 6)).isNotEqualTo(second.substring(0, 6));
    }

    // ------------------------------------------------------------------------------------ storage

    @Test
    void creatingATableStoresTheSha256HashAndARecoverableEncryptedTokenButNeverThePlaintext() {
        Response created = createTable(casaAdmin, "Table 1");
        UUID tableId = UUID.fromString(created.json("$.id"));

        String plaintext = decryptStoredToken(casaId, tableId);

        assertThat(plaintext).matches(SCENE_PATTERN);
        assertThat(jdbc.queryForObject("select scene_token_hash from dining_chairs where table_id = ?", byte[].class,
                tableId)).isEqualTo(sha256(plaintext));
        assertThat(jdbc.queryForObject("select scene_token_ciphertext from dining_chairs where table_id = ?", byte[].class,
                tableId)).isNotEqualTo(plaintext.getBytes(StandardCharsets.UTF_8));
        assertThat(jdbc.queryForObject("select row_to_json(c)::text from dining_chairs c where table_id = ?", String.class,
                tableId)).doesNotContain(plaintext);
        assertThat(created.body()).doesNotContain(plaintext);
        assertThat(jdbc.queryForObject("select scene_token_hash from dining_chairs where table_id = ?", byte[].class,
                tableId)).hasSize(32);
    }

    @Test
    void theHashIsUniqueAcrossAllRestaurantsInTheDatabase() {
        UUID tableId = UUID.fromString(createTable(casaAdmin, "Table 1").json("$.id"));
        byte[] existing = jdbc.queryForObject(
                "select scene_token_hash from dining_chairs where table_id = ?", byte[].class, tableId);
        String azulAdmin = token(azulId, "ADMIN");
        UUID azulTable = UUID.fromString(createTable(azulAdmin, "Table X").json("$.id"));

        assertThatThrownBy(() -> jdbc.update(
                "update dining_chairs set scene_token_hash = ? where table_id = ?", existing, azulTable))
                .hasMessageContaining("dining_chairs_scene_token_hash_key");
    }

    @Test
    void theEncryptedTokenIsBoundToItsRestaurantAndTableSoARowSwapCannotRevealIt() {
        UUID tableA = UUID.fromString(createTable(casaAdmin, "Table 1").json("$.id"));
        UUID tableB = UUID.fromString(createTable(casaAdmin, "Table 2").json("$.id"));
        UUID chairA = firstChairId(tableA);
        UUID chairB = firstChairId(tableB);
        EncryptedValue storedForA = storedToken(tableA);

        assertThat(scenes.open(storedForA, new TenantId(casaId), chairA)).matches(SCENE_PATTERN);
        assertThatThrownBy(() -> scenes.open(storedForA, new TenantId(casaId), chairB))
                .isInstanceOf(CredentialCipherException.class);
        assertThatThrownBy(() -> scenes.open(storedForA, new TenantId(azulId), chairA))
                .isInstanceOf(CredentialCipherException.class);
    }

    @Test
    void theTokenIsSealedWithThePurposeSceneTokenAndNoPaymentEnvironment() {
        UUID tableId = UUID.fromString(createTable(casaAdmin, "Table 1").json("$.id"));
        UUID chairId = firstChairId(tableId);

        String plaintext = cipher.decrypt(storedToken(tableId),
                AssociatedData.forSubject("scene-token", casaId, chairId));

        assertThat(plaintext).matches(SCENE_PATTERN);
        assertThat(AssociatedData.forSubject("scene-token", casaId, chairId).environment()).isNull();
    }

    // ------------------------------------------------------------------------------- collision retry

    @Test
    void aCollidingTokenIsDiscardedAndAFreshOneIsIssued() {
        UUID tableId = UUID.fromString(createTable(casaAdmin, "Table 1").json("$.id"));
        byte[] taken = Base64.getUrlDecoder().decode(decryptStoredToken(casaId, tableId));
        byte[] fresh = new byte[24];
        new Random(7).nextBytes(fresh);
        SceneTokenService service = serviceWith(taken, taken, fresh);

        SceneToken issued = service.issue();

        assertThat(issued.value()).isEqualTo(Base64.getUrlEncoder().withoutPadding().encodeToString(fresh));
    }

    @Test
    void issuingGivesUpInsteadOfLoopingForeverWhenTheRandomSourceKeepsColliding() {
        UUID tableId = UUID.fromString(createTable(casaAdmin, "Table 1").json("$.id"));
        byte[] taken = Base64.getUrlDecoder().decode(decryptStoredToken(casaId, tableId));
        SceneTokenService service = serviceWith(taken, taken, taken, taken, taken, taken, taken, taken, taken, taken);

        assertThatThrownBy(service::issue).isInstanceOf(IllegalStateException.class)
                .message().doesNotContain(Base64.getUrlEncoder().withoutPadding().encodeToString(taken));
    }

    // ----------------------------------------------------------------------------------- regeneration

    @Test
    void regeneratingReplacesTheTokenAndTheOldOneStopsResolvingAtOnce() {
        UUID tableId = UUID.fromString(createTable(casaAdmin, "Table 1").json("$.id"));
        String oldToken = decryptStoredToken(casaId, tableId);
        assertThat(scenes.resolve(oldToken)).isPresent();

        Response regenerated = api.staff("POST", TABLES + "/" + tableId + "/regenerate-token", casaAdmin, null);

        assertThat(regenerated.status()).as(regenerated.body()).isEqualTo(200);
        String newToken = decryptStoredToken(casaId, tableId);
        assertThat(newToken).isNotEqualTo(oldToken).matches(SCENE_PATTERN);
        assertThat(scenes.resolve(oldToken)).isEmpty();
        assertThat(scenes.resolve(newToken)).isPresent();
        assertThat(regenerated.body()).doesNotContain(oldToken).doesNotContain(newToken);
        assertThat(count("dining_tables", casaId)).isEqualTo(1);
    }

    @Test
    void concurrentRegenerationsNeverLeaveAHashThatDisagreesWithTheEncryptedToken() throws Exception {
        UUID tableId = UUID.fromString(createTable(casaAdmin, "Table 1").json("$.id"));
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> results = new java.util.ArrayList<>();
            for (int i = 0; i < 16; i++) {
                Callable<Integer> call = () -> api.staff("POST", TABLES + "/" + tableId + "/regenerate-token",
                        casaAdmin, null).status();
                results.add(pool.submit(call));
            }
            for (Future<Integer> result : results) {
                assertThat(result.get()).isEqualTo(200);
            }
        } finally {
            pool.shutdownNow();
        }

        String current = decryptStoredToken(casaId, tableId);
        assertThat(jdbc.queryForObject("select scene_token_hash from dining_chairs where table_id = ?", byte[].class,
                tableId)).isEqualTo(sha256(current));
        assertThat(scenes.resolve(current)).isPresent();
    }

    @Test
    void regeneratingClearsAnEarlierExpiryUnlessANewOneIsGiven() {
        UUID tableId = UUID.fromString(createTable(casaAdmin, "Table 1").json("$.id"));
        jdbc.update("update dining_chairs set scene_token_expires_at = now() + interval '1 day' where table_id = ?", tableId);

        api.staff("POST", TABLES + "/" + tableId + "/regenerate-token", casaAdmin, null);

        assertThat(jdbc.queryForObject("select scene_token_expires_at from dining_chairs where table_id = ?",
                java.sql.Timestamp.class, tableId)).isNull();
    }

    // ----------------------------------------------------------------------------------- resolution

    @Test
    void resolvingAnActiveTokenReturnsTheTenantTableAndDisplayIdentityOnly() {
        UUID tableId = UUID.fromString(createTable(casaAdmin, "Patio 4").json("$.id"));

        TableResolution resolution = scenes.resolve(decryptStoredToken(casaId, tableId)).orElseThrow();

        assertThat(resolution.tenantId()).isEqualTo(new TenantId(casaId));
        assertThat(resolution.tableId()).isEqualTo(tableId);
        assertThat(resolution.tableLabel()).isEqualTo("Patio 4");
        assertThat(resolution.chairId()).isEqualTo(firstChairId(tableId));
        assertThat(resolution.chairLabel()).isEqualTo("Chair 01");
        assertThat(resolution.orderingEnabled()).isTrue();
        assertThat(resolution.restaurantSlug()).isEqualTo("casa-verde");
        assertThat(resolution.restaurantName()).isEqualTo("casa-verde");
    }

    @Test
    void anInactiveExpiredOrRotatedTokenDoesNotResolveButAFutureExpiryDoes() {
        UUID tableId = UUID.fromString(createTable(casaAdmin, "Table 1").json("$.id"));
        String token = decryptStoredToken(casaId, tableId);

        jdbc.update("update dining_chairs set scene_token_expires_at = ? where table_id = ?",
                java.sql.Timestamp.from(clock.instant().plusSeconds(3600)), tableId);
        assertThat(scenes.resolve(token)).isPresent();

        jdbc.update("update dining_chairs set scene_token_issued_at = now() - interval '2 days', "
                + "scene_token_expires_at = now() - interval '1 second' where table_id = ?", tableId);
        assertThat(scenes.resolve(token)).isEmpty();

        jdbc.update("update dining_chairs set scene_token_expires_at = null where table_id = ?", tableId);
        jdbc.update("update dining_tables set active = false where id = ?", tableId);
        assertThat(scenes.resolve(token)).isEmpty();

        jdbc.update("update dining_tables set active = true where id = ?", tableId);
        assertThat(scenes.resolve(token)).isPresent();

        jdbc.update("update restaurants set active = false where id = ?", casaId);
        assertThat(scenes.resolve(token)).isEmpty();
    }

    @Test
    void malformedInputIsRejectedWithoutErrorsOrLookups() {
        for (String bad : new String[] {null, "", " ", "short", "A".repeat(31), "A".repeat(33), "A".repeat(32) + "=",
                "A".repeat(31) + "!", "A".repeat(31) + " ", "%41".repeat(10) + "AA", "../../etc/passwd/xxxxxxxxxxxxxx",
                "A".repeat(10_000)}) {
            assertThat(scenes.resolve(bad)).as("input %s", bad == null ? null : bad.length()).isEmpty();
        }
    }

    @Test
    void aWellFormedTokenThatWasNeverIssuedDoesNotResolve() {
        assertThat(scenes.resolve(scenes.issue().value())).isEmpty();
    }

    // ------------------------------------------------------------------------------------- the QR

    @Test
    void theQrDownloadEncodesTheCustomerSceneUrlAndNothingThatIdentifiesTheRestaurantOrTable() {
        UUID tableId = UUID.fromString(createTable(casaAdmin, "Table 1").json("$.id"));
        String token = decryptStoredToken(casaId, tableId);

        Response qr = api.staff("GET", TABLES + "/" + tableId + "/qr.svg", casaAdmin, null);

        assertThat(qr.status()).isEqualTo(200);
        String url = customerBaseUrl + "/t/" + token;
        assertThat(qr.body()).isEqualTo(QrSvg.render(url, "Table 1", "Chair 01"));
        assertThat(url).doesNotContain(casaId.toString()).doesNotContain(tableId.toString())
                .doesNotContain("casa-verde").doesNotContain("Table");
        assertThat(qr.body()).doesNotContain(token).doesNotContain(tableId.toString())
                .doesNotContain(casaId.toString());
        assertThat(qr.header("Content-Type")).startsWith("image/svg+xml");
        assertThat(qr.header("Content-Disposition")).startsWith("attachment;")
                .contains("filename=\"table-1-chair-01-qr.svg\"");
        assertThat(qr.header("Cache-Control")).contains("no-store");
        assertThat(qr.header("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(qr.header("Content-Security-Policy")).contains("default-src 'none'");
    }

    @Test
    void afterRegenerationTheQrEncodesTheNewTokenOnly() {
        UUID tableId = UUID.fromString(createTable(casaAdmin, "Table 1").json("$.id"));
        String oldToken = decryptStoredToken(casaId, tableId);
        api.staff("POST", TABLES + "/" + tableId + "/regenerate-token", casaAdmin, null);
        String newToken = decryptStoredToken(casaId, tableId);

        Response qr = api.staff("GET", TABLES + "/" + tableId + "/qr.svg", casaAdmin, null);

        assertThat(qr.body()).isEqualTo(QrSvg.render(customerBaseUrl + "/t/" + newToken, "Table 1", "Chair 01"));
        assertThat(qr.body()).isNotEqualTo(QrSvg.render(customerBaseUrl + "/t/" + oldToken, "Table 1", "Chair 01"));
    }

    @Test
    void theDownloadFileNameIsSafeEvenForAnAwkwardLabel() {
        UUID tableId = UUID.fromString(createTable(casaAdmin, "Patio \"A\" / Bar; ñ").json("$.id"));

        Response qr = api.staff("GET", TABLES + "/" + tableId + "/qr.svg", casaAdmin, null);

        assertThat(qr.status()).isEqualTo(200);
        assertThat(qr.header("Content-Disposition")).matches("attachment; filename=\"[A-Za-z0-9._-]+\"");
    }

    // --------------------------------------------------------------------------------------- helpers

    private SceneTokenService serviceWith(byte[]... draws) {
        Queue<byte[]> queue = new ArrayDeque<>(List.of(draws));
        Random scripted = new Random() {
            @Override
            public void nextBytes(byte[] bytes) {
                byte[] next = queue.remove();
                System.arraycopy(next, 0, bytes, 0, bytes.length);
            }
        };
        return new SceneTokenService(jdbcClient, cipher, restaurantDirectory, clock, scripted);
    }

    private Response createTable(String token, String label) {
        Response response = api.staff("POST", TABLES, token,
                Map.of("label", label, "chairLabels", List.of("Chair 01")));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response;
    }

    private UUID firstChairId(UUID tableId) {
        return jdbc.queryForObject("""
                select id from dining_chairs
                where table_id = ? and archived_at is null
                order by display_order, id limit 1
                """, UUID.class, tableId);
    }

    private EncryptedValue storedToken(UUID tableId) {
        return jdbc.queryForObject(
                "select scene_token_key_version, scene_token_nonce, scene_token_ciphertext "
                        + "from dining_chairs where id = ?",
                (rs, row) -> new EncryptedValue(rs.getInt(1), rs.getBytes(2), rs.getBytes(3)),
                firstChairId(tableId));
    }

    private String decryptStoredToken(UUID restaurantId, UUID tableId) {
        UUID chairId = firstChairId(tableId);
        return cipher.decrypt(storedToken(tableId), AssociatedData.forSubject("scene-token", restaurantId, chairId));
    }

    private long count(String table, UUID restaurantId) {
        return jdbc.queryForObject("select count(*) from " + table + " where restaurant_id = ?", Long.class,
                restaurantId);
    }

    private UUID restaurant(String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, slug);
        return id;
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
