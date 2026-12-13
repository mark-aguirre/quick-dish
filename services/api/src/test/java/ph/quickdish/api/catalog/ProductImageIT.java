package ph.quickdish.api.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.catalog.ApiClient.Part;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.catalog.ApiClient.Response;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.storage.ObjectStorage;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.storage.ObjectStorageException;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.storage.TestObjectStore;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.tenant.TenantId;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Object;

/** The product-image boundary, end to end against a real S3-compatible server. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class ProductImageIT {
    private static final String UPLOAD = "/api/staff/v1/product-images";
    private static final String KEY_PATTERN = "restaurants/%s/products/[0-9a-f-]{36}\\.(jpg|png|webp)";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @DynamicPropertySource
    static void objectStore(DynamicPropertyRegistry registry) {
        TestObjectStore.register(registry);
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @MockitoSpyBean
    private ObjectStorage objectStorage;
    @LocalServerPort
    private int port;

    private S3Client s3;
    private ApiClient api;
    private UUID casaId;
    private UUID azulId;
    private String casaAdmin;
    private String casaKitchen;
    private String azulAdmin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        s3 = TestObjectStore.client();
        emptyBucket();
        api = new ApiClient(port);
        casaId = restaurant("casa-verde");
        azulId = restaurant("casa-azul");
        casaAdmin = token(casaId, "ADMIN");
        casaKitchen = token(casaId, "KITCHEN");
        azulAdmin = token(azulId, "ADMIN");
    }

    // ------------------------------------------------------------------------------------ accepted

    static Stream<Arguments> validImages() {
        return Stream.of(
                Arguments.of("png", "image/png", TestImages.png(32, 24)),
                Arguments.of("jpg", "image/jpeg", TestImages.jpeg(32, 24)),
                Arguments.of("webp", "image/webp", TestImages.webp(32, 24, 40)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validImages")
    void storesAnImageUnderTheAuthenticatedRestaurantsPrefixAndIgnoresTheClientFilename(
            String extension, String contentType, byte[] content) throws Exception {
        Response response = api.multipart(UPLOAD, casaAdmin, List.of(
                Part.file("file", "../../../etc/CUSTOM-NAME.exe", contentType, content)));

        assertThat(response.status()).as(response.body()).isEqualTo(201);
        String id = response.json("$.id");
        assertThat(response.<String>json("$.url")).isEqualTo("/api/public/v1/product-images/" + id);
        assertThat(response.<String>json("$.contentType")).isEqualTo(contentType);
        assertThat(response.<Number>json("$.sizeBytes").longValue()).isEqualTo(content.length);
        assertThat(response.<Number>json("$.width").intValue()).isEqualTo(32);
        assertThat(response.<Number>json("$.height").intValue()).isEqualTo(24);

        String key = jdbc.queryForObject("select object_key from product_images where id = ?::uuid", String.class, id);
        assertThat(key).matches(KEY_PATTERN.formatted(casaId)).endsWith("." + extension);
        assertThat(keys()).containsExactly(key);
        assertThat(s3.getObject(GetObjectRequest.builder().bucket(TestObjectStore.BUCKET).key(key).build(),
                ResponseTransformer.toBytes()).asByteArray()).isEqualTo(content);
        assertThat(s3.headObject(HeadObjectRequest.builder().bucket(TestObjectStore.BUCKET).key(key).build())
                .contentType()).isEqualTo(contentType);
        assertThat(jdbc.queryForMap("select restaurant_id, content_type, size_bytes from product_images "
                + "where id = ?::uuid", id)).containsEntry("restaurant_id", casaId)
                .containsEntry("content_type", contentType).containsEntry("size_bytes", (long) content.length);

        // Nothing internal reaches the browser-facing response.
        assertThat(response.body()).doesNotContain("restaurants/").doesNotContain(key).doesNotContain("CUSTOM-NAME")
                .doesNotContain(".exe").doesNotContain(TestObjectStore.ACCESS_KEY)
                .doesNotContain(TestObjectStore.SECRET_KEY).doesNotContain(TestObjectStore.endpoint())
                .doesNotContain(TestObjectStore.BUCKET);
        assertThat(key).doesNotContain("CUSTOM-NAME").doesNotContain("..");
        // An upload that is not attached to a product does not change the published menu.
        assertThat(jdbc.queryForObject("select count(*) from restaurant_menu_versions", Long.class)).isZero();
    }

    @Test
    void theRestaurantComesFromTheTokenEvenWhenTheFormTriesToChooseOne() {
        Response response = api.multipart(UPLOAD, casaAdmin, List.of(
                Part.field("restaurantId", azulId.toString()),
                Part.field("key", "restaurants/" + azulId + "/products/stolen.png"),
                Part.file("file", "a.png", "image/png", TestImages.png(8, 8))));

        assertThat(response.status()).isEqualTo(201);
        assertThat(keys()).hasSize(1).allMatch(key -> key.matches(KEY_PATTERN.formatted(casaId)));
        assertThat(jdbc.queryForObject("select count(*) from product_images where restaurant_id = ?", Long.class,
                azulId)).isZero();
    }

    @Test
    void everyUploadGetsItsOwnObjectKey() {
        byte[] png = TestImages.png(8, 8);

        Response first = api.multipart(UPLOAD, casaAdmin, List.of(Part.file("file", "same.png", "image/png", png)));
        Response second = api.multipart(UPLOAD, casaAdmin, List.of(Part.file("file", "same.png", "image/png", png)));

        assertThat(first.<String>json("$.id")).isNotEqualTo(second.<String>json("$.id"));
        assertThat(keys()).hasSize(2);
    }

    @Test
    void letsAnAdministratorReadTheRestaurantsUploadedImage() {
        byte[] png = TestImages.png(24, 16);
        Response upload = api.multipart(UPLOAD, casaAdmin, List.of(Part.file("file", "dish.png", "image/png", png)));
        String id = upload.json("$.id");

        Response own = api.get(UPLOAD + "/" + id, casaAdmin);
        assertThat(own.status()).isEqualTo(200);
        assertThat(own.header("Content-Type")).startsWith("image/png");
        assertThat(own.header("Cache-Control")).isEqualTo("private, max-age=31536000, immutable");
        assertThat(own.bytes()).isEqualTo(png);

        assertThat(api.get(UPLOAD + "/" + id, azulAdmin).status()).isEqualTo(404);
        assertThat(api.get(UPLOAD + "/" + id, casaKitchen).status()).isEqualTo(403);
    }

    // ----------------------------------------------------------------------------------- size limit

    @Test
    void acceptsAFileOfExactlyFiveMebibytesAndRejectsOneByteMore() {
        byte[] exact = TestImages.padPng(TestImages.png(8, 8), TestImages.FIVE_MIB);
        byte[] over = TestImages.padPng(TestImages.png(8, 8), TestImages.FIVE_MIB + 1);
        assertThat(exact).hasSize(5 * 1024 * 1024);

        Response accepted = api.multipart(UPLOAD, casaAdmin, List.of(Part.file("file", "a.png", "image/png", exact)));
        assertThat(accepted.status()).as(accepted.body()).isEqualTo(201);
        assertThat(accepted.<Number>json("$.sizeBytes").longValue()).isEqualTo(5L * 1024 * 1024);

        Response rejected = api.multipart(UPLOAD, casaAdmin, List.of(Part.file("file", "a.png", "image/png", over)));
        assertThat(rejected.status()).isEqualTo(413);
        assertThat(rejected.header("Content-Type")).startsWith("application/problem+json");
        assertThat(keys()).hasSize(1);
        assertThat(rowCount()).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------ spoofed content

    static Stream<Arguments> unsupportedOrSpoofed() {
        byte[] png = TestImages.png(8, 8);
        byte[] jpeg = TestImages.jpeg(8, 8);
        byte[] exe = TestImages.concat(new byte[] {'M', 'Z', (byte) 0x90, 0, 3, 0, 0, 0}, new byte[256]);
        byte[] html = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.US_ASCII);
        byte[] svg = "<svg xmlns='http://www.w3.org/2000/svg' onload='alert(1)'/>".getBytes(StandardCharsets.US_ASCII);
        byte[] gif = "GIF89a\u0001\u0000\u0001\u0000\u0000\u0000;".getBytes(StandardCharsets.ISO_8859_1);
        return Stream.of(
                Arguments.of("executable named .png, declared png", "logo.png", "image/png", exe),
                Arguments.of("executable declared octet-stream", "logo.png", "application/octet-stream", exe),
                Arguments.of("html named .png", "logo.png", "image/png", html),
                Arguments.of("svg declared svg", "logo.svg", "image/svg+xml", svg),
                Arguments.of("svg declared png", "logo.png", "image/png", svg),
                Arguments.of("gif declared gif", "logo.gif", "image/gif", gif),
                Arguments.of("gif declared png", "logo.png", "image/png", gif),
                Arguments.of("png declared jpeg", "logo.jpg", "image/jpeg", png),
                Arguments.of("jpeg declared png", "logo.png", "image/png", jpeg),
                Arguments.of("png declared html", "logo.png", "text/html", png),
                Arguments.of("png declared octet-stream", "logo.png", "application/octet-stream", png),
                Arguments.of("png with parameters-only type", "logo.png", "image/png-evil", png));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unsupportedOrSpoofed")
    void rejectsSpoofedAndUnsupportedUploadsWithoutStoringAnything(
            String name, String filename, String contentType, byte[] content) {
        Response response = api.multipart(UPLOAD, casaAdmin, List.of(Part.file("file", filename, contentType, content)));

        assertThat(response.status()).as(response.body()).isEqualTo(415);
        assertThat(response.header("Content-Type")).startsWith("application/problem+json");
        assertThat(response.body()).doesNotContain("alert(1)").doesNotContain(filename);
        assertThat(keys()).isEmpty();
        assertThat(rowCount()).isZero();
    }

    @Test
    void anUploadWithoutAContentTypeIsRejectedEvenWhenTheBytesAreAnImage() {
        Response response = api.multipart(UPLOAD, casaAdmin,
                List.of(Part.file("file", "a.png", null, TestImages.png(8, 8))));

        assertThat(response.status()).isEqualTo(415);
        assertThat(keys()).isEmpty();
    }

    // ------------------------------------------------------------------------------------- polyglots

    static Stream<Arguments> hostileImages() {
        byte[] png = TestImages.png(8, 8);
        byte[] jpeg = TestImages.jpeg(8, 8);
        byte[] webp = TestImages.webp(8, 8, 16);
        byte[] script = "<script>fetch('//evil')</script>".getBytes(StandardCharsets.US_ASCII);
        byte[] zip = {'P', 'K', 3, 4, 20, 0, 0, 0};
        return Stream.of(
                Arguments.of("png then script", "image/png", TestImages.withTrailing(png, script)),
                Arguments.of("png then zip", "image/png", TestImages.withTrailing(png, zip)),
                Arguments.of("png with php in text chunk", "image/png",
                        TestImages.pngWithText(png, "<?php system($_GET[1]);")),
                Arguments.of("jpeg then zip", "image/jpeg", TestImages.withTrailing(jpeg, zip)),
                Arguments.of("jpeg with script comment", "image/jpeg", TestImages.jpegWithComment(jpeg,
                        "<script>x</script>")),
                Arguments.of("webp then script", "image/webp", TestImages.withTrailing(webp, script)),
                Arguments.of("webp with html metadata", "image/webp",
                        TestImages.webpWithMetadata(8, 8, "<!DOCTYPE html>")),
                Arguments.of("truncated png", "image/png", java.util.Arrays.copyOf(png, png.length / 2)),
                Arguments.of("png signature only", "image/png", TestImages.pngSignatureOnly()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("hostileImages")
    void rejectsPolyglotAndBrokenImagesWithoutStoringAnything(String name, String contentType, byte[] content) {
        Response response = api.multipart(UPLOAD, casaAdmin, List.of(Part.file("file", "a.bin", contentType, content)));

        assertThat(response.status()).as(response.body()).isEqualTo(400);
        assertThat(response.body()).doesNotContain("<script>").doesNotContain("<?php").doesNotContain("evil");
        assertThat(keys()).isEmpty();
        assertThat(rowCount()).isZero();
    }

    @Test
    void rejectsAnEmptyFileAndAMissingFilePart() {
        Response empty = api.multipart(UPLOAD, casaAdmin, List.of(Part.file("file", "a.png", "image/png", new byte[0])));
        Response missing = api.multipart(UPLOAD, casaAdmin, List.of(Part.field("note", "hello")));
        Response misnamed = api.multipart(UPLOAD, casaAdmin,
                List.of(Part.file("image", "a.png", "image/png", TestImages.png(8, 8))));
        Response notMultipart = api.send("POST", UPLOAD, casaAdmin, Map.of("file", "x"));

        assertThat(empty.status()).isEqualTo(400);
        assertThat(missing.status()).isEqualTo(400);
        assertThat(misnamed.status()).isEqualTo(400);
        assertThat(notMultipart.status()).isEqualTo(415);
        assertThat(keys()).isEmpty();
    }

    // ----------------------------------------------------------------------------------- authorization

    @Test
    void onlyAdminsCanUpload() {
        List<Part> parts = List.of(Part.file("file", "a.png", "image/png", TestImages.png(8, 8)));

        assertThat(api.multipart(UPLOAD, null, parts).status()).isEqualTo(401);
        assertThat(api.multipart(UPLOAD, "garbage", parts).status()).isEqualTo(401);
        assertThat(api.multipart(UPLOAD, casaKitchen, parts).status()).isEqualTo(403);
        assertThat(keys()).isEmpty();
        assertThat(rowCount()).isZero();
    }

    // ---------------------------------------------------------------------- replacement and deletion

    @Test
    void replacingAndDeletingProductImagesTouchesOnlyTheOwnRestaurantsObjects() {
        String casaImageA = upload(casaAdmin);
        String casaImageB = upload(casaAdmin);
        String azulImage = upload(azulAdmin);
        String casaKeyA = keyOf(casaImageA);
        String casaKeyB = keyOf(casaImageB);
        String azulKey = keyOf(azulImage);
        String category = category(casaAdmin);
        Response product = api.send("POST", "/api/staff/v1/products", casaAdmin, productBody(category, casaImageA));
        assertThat(product.status()).as(product.body()).isEqualTo(201);
        String productId = product.json("$.id");
        assertThat(product.<String>json("$.imageUrl")).isEqualTo("/api/public/v1/product-images/" + casaImageA);

        // Another restaurant cannot point a product at this restaurant's image, or the reverse.
        String azulCategory = category(azulAdmin);
        assertThat(api.send("POST", "/api/staff/v1/products", azulAdmin, productBody(azulCategory, casaImageB))
                .status()).isEqualTo(400);
        assertThat(api.send("POST", "/api/staff/v1/products", casaAdmin, productBody(category, azulImage)).status())
                .isEqualTo(400);
        assertThat(keys()).containsExactlyInAnyOrder(casaKeyA, casaKeyB, azulKey);

        // Replacing releases the old image and its object, and nothing else.
        Response replaced = api.send("PUT", "/api/staff/v1/products/" + productId, casaAdmin,
                productBody(category, casaImageB));
        assertThat(replaced.status()).as(replaced.body()).isEqualTo(200);
        assertThat(keys()).containsExactlyInAnyOrder(casaKeyB, azulKey);
        assertThat(rowCount()).isEqualTo(2);

        // Deleting the product releases its image.
        assertThat(api.send("DELETE", "/api/staff/v1/products/" + productId, casaAdmin, null).status())
                .isEqualTo(204);
        assertThat(keys()).containsExactly(azulKey);
        assertThat(jdbc.queryForObject("select count(*) from product_images where restaurant_id = ?", Long.class,
                azulId)).isEqualTo(1);
    }

    @Test
    void anImageThatIsNeverAttachedSurvivesUntilAProductReplacesIt() {
        String image = upload(casaAdmin);

        assertThat(keys()).containsExactly(keyOf(image));
        assertThat(rowCount()).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------- failures

    @Test
    void aStorageOutageIsReportedAsUnavailableAndLeavesNoRow() {
        doThrow(new ObjectStorageException("storage is down", new RuntimeException("connect to secret-host:9000")))
                .when(objectStorage).put(anyString(), any(), anyString());

        Response response = api.multipart(UPLOAD, casaAdmin,
                List.of(Part.file("file", "a.png", "image/png", TestImages.png(8, 8))));

        assertThat(response.status()).isEqualTo(503);
        assertThat(response.header("Content-Type")).startsWith("application/problem+json");
        assertThat(response.body()).doesNotContain("secret-host").doesNotContain("storage is down");
        assertThat(rowCount()).isZero();
        assertThat(keys()).isEmpty();
    }

    // ------------------------------------------------------------------------------------ helpers

    private String upload(String token) {
        Response response = api.multipart(UPLOAD, token, List.of(
                Part.file("file", "a.png", "image/png", TestImages.png(8, 8))));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response.json("$.id");
    }

    private String category(String token) {
        Response response = api.send("POST", "/api/staff/v1/categories", token,
                Map.of("name", "Mains", "position", 0, "available", true));
        return response.json("$.id");
    }

    private static Map<String, Object> productBody(String categoryId, String imageId) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("categoryId", categoryId);
        body.put("name", "Sisig " + UUID.randomUUID());
        body.put("priceCentavos", 18_000);
        body.put("position", 0);
        body.put("available", true);
        body.put("chefRecommended", false);
        body.put("taxTreatment", "VATABLE");
        body.put("statutoryDiscountEligible", true);
        body.put("imageId", imageId);
        body.put("modifierGroups", List.of());
        return body;
    }

    private String keyOf(String imageId) {
        return jdbc.queryForObject("select object_key from product_images where id = ?::uuid", String.class, imageId);
    }

    private long rowCount() {
        return jdbc.queryForObject("select count(*) from product_images", Long.class);
    }

    private UUID restaurant(String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, slug);
        return id;
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }

    private List<String> keys() {
        List<String> keys = new ArrayList<>();
        try {
            for (S3Object object : s3.listObjectsV2Paginator(
                    ListObjectsV2Request.builder().bucket(TestObjectStore.BUCKET).build()).contents()) {
                keys.add(object.key());
            }
        } catch (NoSuchBucketException e) {
            // Nothing has been stored yet: the application creates the bucket on first use.
        }
        return keys;
    }

    private void emptyBucket() {
        List<String> keys = keys();
        if (!keys.isEmpty()) {
            s3.deleteObjects(builder -> builder.bucket(TestObjectStore.BUCKET).delete(Delete.builder()
                    .objects(keys.stream().map(key -> ObjectIdentifier.builder().key(key).build()).toList())
                    .build()));
        }
    }
}
