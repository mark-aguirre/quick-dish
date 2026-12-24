package ph.quickdish.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;
import ph.quickdish.api.audit.AuditEvent;

/**
 * Guards the checked-in OpenAPI baseline: it is OpenAPI 3.1, every reference resolves, the Task 3
 * operations are present, and no response schema can carry a secret.
 */
class OpenApiContractTest {

    private static final Path CONTRACT = Path.of("..", "..", "contracts", "openapi", "quickdish.yaml");
    private static final Pattern REF = Pattern.compile("^\\s*\\$ref:\\s*'#/([^']+)'\\s*$");

    /** The permission each staff tab operation names, which is what its description has to state. */
    private static final Map<String, String> TAB_PERMISSIONS = Map.ofEntries(
            Map.entry("get /api/staff/v1/tabs", "TAB_READ"),
            Map.entry("get /api/staff/v1/tabs/{tabId}", "TAB_READ"),
            Map.entry("post /api/staff/v1/tabs", "TAB_OPEN"),
            Map.entry("post /api/staff/v1/tabs/{tabId}/rounds", "ORDER_CREATE"),
            Map.entry("post /api/staff/v1/tabs/{tabId}/splits", "TAB_SPLIT_CREATE"),
            Map.entry("post /api/staff/v1/tabs/{tabId}/close", "TAB_CLOSE"),
            Map.entry("post /api/staff/v1/tabs/{tabId}/move", "TAB_MOVE"),
            Map.entry("post /api/staff/v1/tabs/{tabId}/shares/{shareId}/void", "TAB_SHARE_VOID"),
            Map.entry("post /api/staff/v1/tabs/{tabId}/shares/{shareId}/refunds", "TAB_SHARE_REFUND"),
            Map.entry("get /api/staff/v1/tabs/{tabId}/shares/{shareId}/receipt", "RECEIPT_READ"));

    private static Map<String, Object> document;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void load() throws IOException {
        try (Reader reader = Files.newBufferedReader(CONTRACT)) {
            document = new Yaml().load(reader);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    private static Object at(Object root, String... keys) {
        Object current = root;
        for (String key : keys) {
            current = map(current).get(key);
        }
        return current;
    }

    @Test
    void isOpenApi31() {
        assertThat((String) document.get("openapi")).startsWith("3.1.");
    }

    @Test
    void documentsTheTaskThreeOperationsBehindTheOperatorKey() {
        Object provision = at(document, "paths", "/api/internal/v1/restaurants", "post");
        Object credentials = at(document, "paths", "/api/internal/v1/restaurants/{restaurantId}/paymongo-credentials",
                "put");

        assertThat(provision).isNotNull();
        assertThat(credentials).isNotNull();
        assertThat(at(provision, "operationId")).isEqualTo("provisionRestaurant");
        assertThat(at(credentials, "operationId")).isEqualTo("putPaymongoCredentials");
        assertThat(at(provision, "security")).isEqualTo(List.of(Map.of("OperatorKey", List.of())));
        assertThat(at(credentials, "security")).isEqualTo(List.of(Map.of("OperatorKey", List.of())));
        assertThat(map(at(provision, "responses")).keySet()).contains("200", "201", "400", "401", "409");
        assertThat(map(at(credentials, "responses")).keySet()).contains("200", "400", "401", "404", "409");
        assertThat(at(document, "components", "securitySchemes", "OperatorKey", "name")).isEqualTo("X-Operator-Key");
    }

    @Test
    void documentsTheTaskFourStaffAuthOperations() {
        for (String path : List.of("login", "refresh", "logout")) {
            Object operation = at(document, "paths", "/api/staff/v1/auth/" + path, "post");
            assertThat(operation).as(path).isNotNull();
            assertThat(at(operation, "operationId")).isEqualTo(Map.of("login", "staffLogin", "refresh", "staffRefresh",
                    "logout", "staffLogout").get(path));
            // Public by design: the caller proves itself with credentials or a refresh token in the body.
            assertThat(at(operation, "security")).isEqualTo(List.of());
        }
        assertThat(map(at(document, "paths", "/api/staff/v1/auth/login", "post", "responses")).keySet())
                .contains("200", "400", "401", "429");
        assertThat(map(at(document, "paths", "/api/staff/v1/auth/refresh", "post", "responses")).keySet())
                .contains("200", "400", "401");
        assertThat(map(at(document, "paths", "/api/staff/v1/auth/logout", "post", "responses")).keySet())
                .contains("204", "400");
        assertThat(at(document, "components", "securitySchemes", "StaffBearer", "scheme")).isEqualTo("bearer");
        assertThat(at(document, "components", "securitySchemes", "StaffBearer", "bearerFormat")).isEqualTo("JWT");
    }

    @Test
    void staffAuthSchemasMatchTheServerContract() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        assertThat(at(schemas, "StaffLoginRequest", "required"))
                .isEqualTo(List.of("restaurantSlug", "email", "password"));
        assertThat(at(schemas, "StaffLoginRequest", "additionalProperties")).isEqualTo(false);
        assertThat(at(schemas, "StaffLoginRequest", "properties", "password", "writeOnly")).isEqualTo(true);
        assertThat(at(schemas, "StaffRefreshRequest", "required")).isEqualTo(List.of("restaurantSlug", "refreshToken"));
        assertThat(at(schemas, "StaffRefreshRequest", "additionalProperties")).isEqualTo(false);
        assertThat(at(schemas, "StaffRefreshRequest", "properties", "refreshToken", "writeOnly")).isEqualTo(true);
        assertThat(at(schemas, "StaffSession", "required"))
                .isEqualTo(List.of("accessToken", "refreshToken", "expiresInSeconds", "profile"));
        assertThat(map(at(schemas, "StaffProfile", "properties")).keySet())
                .containsExactlyInAnyOrder("id", "restaurantId", "email", "displayName", "roles")
                .noneMatch(property -> property.toLowerCase().contains("password") || property.toLowerCase().contains("hash"));
    }

    @Test
    void documentsTheTaskFiveCatalogOperationsForAdminsOnly() {
        Map<String, String> operations = Map.ofEntries(
                Map.entry("get /api/staff/v1/categories", "listCategories"),
                Map.entry("post /api/staff/v1/categories", "createCategory"),
                Map.entry("get /api/staff/v1/categories/{categoryId}", "getCategory"),
                Map.entry("put /api/staff/v1/categories/{categoryId}", "updateCategory"),
                Map.entry("delete /api/staff/v1/categories/{categoryId}", "deleteCategory"),
                Map.entry("get /api/staff/v1/products", "listProducts"),
                Map.entry("post /api/staff/v1/products", "createProduct"),
                Map.entry("get /api/staff/v1/products/{productId}", "getProduct"),
                Map.entry("put /api/staff/v1/products/{productId}", "updateProduct"),
                Map.entry("delete /api/staff/v1/products/{productId}", "deleteProduct"),
                Map.entry("patch /api/staff/v1/products/{productId}/availability", "setProductAvailability"),
                Map.entry("post /api/staff/v1/products/{productId}/restock", "restockProduct"),
                Map.entry("post /api/staff/v1/product-images", "uploadProductImage"),
                Map.entry("get /api/staff/v1/product-images/{imageId}", "getProductImage"));

        operations.forEach((route, operationId) -> {
            String[] parts = route.split(" ");
            Object operation = at(document, "paths", parts[1], parts[0]);
            assertThat(operation).as(route).isNotNull();
            assertThat(at(operation, "operationId")).as(route).isEqualTo(operationId);
            assertThat(at(operation, "security")).as(route).isEqualTo(List.of(Map.of("StaffBearer", List.of())));
            assertThat(map(at(operation, "responses")).keySet()).as(route).contains("401", "403");
            assertThat(String.valueOf(at(operation, "description"))).as(route).contains("ADMIN");
        });
        assertThat(map(at(document, "paths", "/api/staff/v1/categories", "post", "responses")).keySet())
                .contains("201", "400");
        assertThat(map(at(document, "paths", "/api/staff/v1/products", "post", "responses")).keySet())
                .contains("201", "400", "409");
        assertThat(map(at(document, "paths", "/api/staff/v1/categories/{categoryId}", "delete", "responses")).keySet())
                .contains("204", "404", "409");
        assertThat(map(at(document, "paths", "/api/staff/v1/product-images", "post", "responses")).keySet())
                .contains("201", "400", "413", "415", "503");
    }

    @Test
    void catalogRequestSchemasRejectUnknownPropertiesAndUseIntegerCentavos() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        for (String name : List.of("CategoryRequest", "ProductRequest", "ModifierGroupRequest",
                "ModifierOptionRequest", "AvailabilityRequest", "RestockRequest")) {
            assertThat(at(schemas, name, "additionalProperties")).as(name).isEqualTo(false);
        }
        // Stock is optional on the way in (null is untracked) and the two derived flags are always on the way out.
        assertThat(at(schemas, "ProductRequest", "required")).asList()
                .doesNotContain("stockQuantity", "lowStockThreshold");
        assertThat(at(schemas, "Product", "required")).asList().contains("lowStock", "soldOut");
        assertThat(at(schemas, "StockQuantity", "maximum")).isEqualTo(99999);
        assertThat(at(schemas, "ProductRequest", "required"))
                .asList().contains("categoryId", "name", "priceCentavos", "taxTreatment",
                        "statutoryDiscountEligible", "position", "available", "chefRecommended", "modifierGroups");
        assertThat(at(schemas, "Product", "required")).asList()
                .contains("taxTreatment", "statutoryDiscountEligible", "chefRecommended");
        assertThat(at(schemas, "PublicProduct", "required"))
                .asList().contains("chefRecommended", "mostOrderedRank");
        assertThat(at(schemas, "PublicProduct", "properties", "mostOrderedRank", "minimum")).isEqualTo(1);
        assertThat(at(schemas, "Centavos", "type")).isEqualTo("integer");
        assertThat(at(schemas, "Centavos", "minimum")).isEqualTo(0);
        assertThat(at(schemas, "Centavos", "maximum")).isEqualTo(100000000);
        for (String[] money : new String[][] {{"ProductRequest", "priceCentavos"}, {"Product", "priceCentavos"},
                {"ModifierOptionRequest", "priceDeltaCentavos"}, {"ModifierOption", "priceDeltaCentavos"}}) {
            assertThat(at(schemas, money[0], "properties", money[1], "$ref")).as(money[0])
                    .isEqualTo("#/components/schemas/Centavos");
        }
        assertThat(at(schemas, "ModifierGroupRequest", "properties", "minSelections", "minimum")).isEqualTo(0);
        assertThat(at(schemas, "ModifierGroupRequest", "properties", "maxSelections", "minimum")).isEqualTo(1);
        assertThat(map(at(schemas, "ProductRequest", "properties")).keySet()).doesNotContain("currency", "restaurantId");
        assertThat(at(schemas, "Product", "properties", "currency", "const")).isEqualTo("PHP");
    }

    @Test
    void productImageUploadIsMultipartAndNeverExposesStorageDetails() {
        Object body = at(document, "paths", "/api/staff/v1/product-images", "post", "requestBody");
        assertThat(at(body, "required")).isEqualTo(true);
        assertThat(map(at(body, "content")).keySet()).containsExactly("multipart/form-data");
        Object upload = at(body, "content", "multipart/form-data", "schema");
        assertThat(at(upload, "required")).isEqualTo(List.of("file"));
        assertThat(at(upload, "properties", "file", "format")).isEqualTo("binary");
        assertThat(at(body, "content", "multipart/form-data", "encoding", "file", "contentType"))
                .isEqualTo("image/jpeg, image/png, image/webp");
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        assertThat(map(at(schemas, "ProductImage", "properties")).keySet())
                .containsExactlyInAnyOrder("id", "url", "contentType", "sizeBytes", "width", "height")
                .noneMatch(property -> property.toLowerCase().matches(".*(key|bucket|secret|credential|filename|path).*"));
        assertThat(String.valueOf(at(schemas, "ProductImage", "properties", "url", "pattern")))
                .startsWith("^/api/public/v1/product-images/");
    }

    @Test
    void documentsTheTaskSixStaffTableOperationsForAdminsOnly() {
        Map<String, String> operations = Map.of(
                "get /api/staff/v1/tables", "listTables",
                "post /api/staff/v1/tables", "createTable",
                "patch /api/staff/v1/tables/{tableId}", "updateTable",
                "post /api/staff/v1/tables/{tableId}/regenerate-token", "regenerateTableToken",
                "get /api/staff/v1/tables/{tableId}/qr.svg", "downloadTableQr");
        operations.forEach((route, operationId) -> {
            String[] parts = route.split(" ");
            Object operation = at(document, "paths", parts[1], parts[0]);
            assertThat(operation).as(route).isNotNull();
            assertThat(at(operation, "operationId")).as(route).isEqualTo(operationId);
            assertThat(at(operation, "security")).as(route).isEqualTo(List.of(Map.of("StaffBearer", List.of())));
            assertThat(map(at(operation, "responses")).keySet()).as(route).contains("401", "403");
            assertThat(String.valueOf(at(operation, "description"))).as(route).contains("ADMIN");
        });
        assertThat(map(at(document, "paths", "/api/staff/v1/tables", "post", "responses")).keySet())
                .contains("201", "400", "409");
        assertThat(map(at(document, "paths", "/api/staff/v1/tables/{tableId}", "patch", "responses")).keySet())
                .contains("200", "400", "404", "409");
        assertThat(map(at(document, "paths", "/api/staff/v1/tables/{tableId}/regenerate-token", "post", "responses"))
                .keySet()).contains("200", "400", "404");
        Object qr = at(document, "paths", "/api/staff/v1/tables/{tableId}/qr.svg", "get", "responses", "200");
        assertThat(map(at(qr, "content")).keySet()).containsExactly("image/svg+xml");
        assertThat(map(at(qr, "headers")).keySet()).contains("Content-Disposition", "Cache-Control");
    }

    @Test
    void documentsTheTaskSixPublicMenuOperationsAsUnauthenticatedAndNonDisclosing() {
        Object menu = at(document, "paths", "/api/public/v1/tables/{scene}/menu", "get");
        Object image = at(document, "paths", "/api/public/v1/tables/{scene}/product-images/{imageId}", "get");
        assertThat(menu).isNotNull();
        assertThat(image).isNotNull();
        assertThat(at(menu, "operationId")).isEqualTo("getPublicMenu");
        assertThat(at(image, "operationId")).isEqualTo("getPublicProductImage");
        assertThat(at(menu, "security")).isEqualTo(List.of());
        assertThat(at(image, "security")).isEqualTo(List.of());
        assertThat(map(at(menu, "responses")).keySet()).contains("200", "304", "404", "423", "429");
        assertThat(map(at(menu, "responses", "423", "headers")).keySet())
                .containsExactlyInAnyOrder("X-QuickDish-Table-Label", "X-QuickDish-Chair-Label");
        assertThat(map(at(image, "responses")).keySet()).contains("200", "404", "429", "503");
        assertThat(map(at(menu, "responses", "200", "headers")).keySet()).contains("ETag", "Cache-Control");
        assertThat(map(at(image, "responses", "200", "headers")).keySet())
                .contains("Cache-Control", "X-Content-Type-Options");
        assertThat(at(image, "responses", "200", "headers", "Cache-Control", "schema", "const"))
                .isEqualTo("public,max-age=31536000,immutable");
        assertThat(at(image, "responses", "200", "headers", "X-Content-Type-Options", "schema", "const"))
                .isEqualTo("nosniff");
        assertThat(at(document, "components", "responses", "SceneNotFound", "description").toString())
                .contains("same");
        Object scene = ((List<?>) at(document, "paths", "/api/public/v1/tables/{scene}/menu", "parameters")).get(0);
        assertThat(at(scene, "name")).isEqualTo("scene");
        assertThat(at(scene, "schema", "pattern")).isEqualTo("^[A-Za-z0-9_-]{32}$");
    }

    @Test
    void tableAndPublicMenuSchemasMatchTheServerContractAndLeakNothingInternal() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        for (String name : List.of("CreateTableRequest", "UpdateTableRequest", "RegenerateTokenRequest")) {
            assertThat(at(schemas, name, "additionalProperties")).as(name).isEqualTo(false);
        }
        assertThat(at(schemas, "CreateTableRequest", "required")).isEqualTo(List.of("label", "chairLabels"));
        assertThat(map(at(schemas, "Table", "properties")).keySet())
                .containsExactlyInAnyOrder("id", "label", "active", "tokenIssuedAt", "tokenExpiresAt", "createdAt",
                        "chairCount", "enabledChairCount", "chairs")
                .noneMatch(property -> property.toLowerCase().matches(".*(hash|cipher|nonce|secret|restaurant).*"));
        assertThat(map(at(schemas, "PublicMenu", "properties")).keySet())
                .containsExactlyInAnyOrder("restaurant", "table", "chair", "menuVersion", "ordering",
                        "orderingMode", "hours", "promotions", "categories", "tax", "privacy");
        // The diner is told whether the prices carry VAT, and nothing else of the restaurant's tax identity.
        assertThat(map(at(schemas, "PublicTax", "properties")).keySet()).containsExactly("vatRegistered");
        assertThat(map(at(schemas, "PublicRestaurant", "properties")).keySet())
                .containsExactlyInAnyOrder("name", "slug", "logoUrl");
        assertThat(map(at(schemas, "PublicTable", "properties")).keySet()).containsExactly("label");
        assertThat(map(at(schemas, "PublicChair", "properties")).keySet()).containsExactly("label");
        assertThat(map(at(schemas, "PublicProduct", "properties")).keySet())
                .doesNotContain("imageId", "available", "restaurantId", "objectKey");
        assertThat(String.valueOf(at(schemas, "PublicProduct", "properties", "imageUrl", "pattern")))
                .startsWith("^/api/public/v1/tables/");
    }
    @Test
    void documentsTheTaskSevenOrderStatusRouteAsTokenProtectedAndNonDisclosing() {
        Object status = at(document, "paths", "/api/public/v1/orders/{publicId}", "get");
        assertThat(status).isNotNull();
        assertThat(at(status, "operationId")).isEqualTo("getPublicOrderStatus");
        assertThat(at(status, "security")).isEqualTo(List.of());
        // 429 is the shared rate-limit outcome every public and staff operation now declares.
        assertThat(map(at(status, "responses")).keySet()).containsExactlyInAnyOrder("200", "404", "429");
        assertThat(at(status, "responses", "200", "headers", "Cache-Control", "schema", "const")).isEqualTo("no-store");
        assertThat(at(document, "components", "responses", "OrderNotFound", "description").toString())
                .contains("same");
        List<?> parameters = (List<?>) at(document, "paths", "/api/public/v1/orders/{publicId}", "parameters");
        Object token = parameters.stream().filter(p -> "X-Order-Token".equals(at(p, "name"))).findFirst().orElseThrow();
        assertThat(at(token, "in")).isEqualTo("header");
        assertThat(at(token, "required")).isEqualTo(true);
        assertThat(at(token, "schema", "pattern")).isEqualTo("^[A-Za-z0-9_-]{43}$");
        assertThat(at(document, "paths", "/api/public/v1/orders/{publicId}")).isNotNull();
        assertThat(map(at(document, "paths", "/api/public/v1/orders/{publicId}")).keySet())
                .containsExactlyInAnyOrder("parameters", "get");
    }

    @Test
    void orderSchemasMatchTheServerContractAndLeakNothingInternal() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        assertThat(at(schemas, "OrderStatus", "enum")).isEqualTo(List.of("AWAITING_PAYMENT", "PAYMENT_FAILED", "NEW",
                "ACCEPTED", "PREPARING", "READY", "COMPLETED", "CANCELLED"));
        assertThat(map(at(schemas, "PublicOrder", "properties")).keySet()).containsExactlyInAnyOrder("id",
                "orderNumber", "status", "totalCentavos", "serviceChargeCentavos", "currency", "restaurant", "table",
                "chair", "createdAt", "items",
                "timeline", "promotions", "statutoryClaim", "calculation", "refund", "receiptAvailable");
        assertThat(map(at(schemas, "PublicStatutoryClaim", "properties")).keySet())
                .containsExactlyInAnyOrder("type", "status", "maskedIdReference", "rejectionReason")
                .doesNotContain("customerName", "idReference");
        assertThat(map(at(schemas, "PublicOrderCalculation", "properties")).keySet())
                .contains("version", "vatExemptCentavos", "statutoryDiscountCentavos", "payableCentavos", "provisional");
        assertThat(map(at(schemas, "PublicOrderRestaurant", "properties")).keySet()).containsExactly("name");
        assertThat(map(at(schemas, "PublicOrderItem", "properties")).keySet()).containsExactlyInAnyOrder("name",
                "quantity", "unitPriceCentavos", "note", "lineTotalCentavos", "merchantDiscountCentavos",
                "netLineTotalCentavos", "promotionLabel", "bundleLabel", "modifiers", "cancelledQuantity");
        assertThat(map(at(schemas, "PublicOrderModifier", "properties")).keySet())
                .containsExactlyInAnyOrder("group", "name", "priceDeltaCentavos");
        assertThat(map(at(schemas, "PublicOrderTimelineEntry", "properties")).keySet())
                .containsExactlyInAnyOrder("status", "at");
        for (String name : List.of("PublicOrder", "PublicOrderRestaurant", "PublicOrderItem", "PublicOrderModifier",
                "PublicOrderTimelineEntry")) {
            assertThat(map(at(schemas, name, "properties")).keySet()).as(name)
                    .noneMatch(property -> property.toLowerCase().matches(".*(hash|token|tenant|restaurantid|tableid|productid|optionid|fingerprint|clientrequest|version).*"));
        }
        assertThat(at(schemas, "OrderCentavos", "type")).isEqualTo("integer");
        assertThat(at(schemas, "OrderCentavos", "maximum")).isNull();
    }

    @Test
    void theCheckoutIdempotencyKeyIsACanonicalUuidAndTheRequestCarriesNoPriceOrTable() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        assertThat(at(schemas, "ClientRequestId", "type")).isEqualTo("string");
        assertThat(at(schemas, "ClientRequestId", "format")).isEqualTo("uuid");
        String pattern = String.valueOf(at(schemas, "ClientRequestId", "pattern"));
        assertThat(pattern).isEqualTo("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
        assertThat("0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90").matches(pattern);
        assertThat(List.of("short-key", "req-0000001", "0B7E4A52-3C1D-4F6A-9D0E-5A8C2B1F7E90",
                "0b7e4a523c1d4f6a9d0e5a8c2b1f7e90")).noneMatch(text -> text.matches(pattern));
        assertThat(at(schemas, "ClientRequestId", "description").toString()).contains("same order token");
        assertThat(at(schemas, "CheckoutRequest", "additionalProperties")).isEqualTo(false);
        assertThat(at(schemas, "CheckoutRequest", "required")).isEqualTo(List.of("clientRequestId", "items"));
        assertThat(at(schemas, "CheckoutRequest", "properties", "clientRequestId", "$ref"))
                .isEqualTo("#/components/schemas/ClientRequestId");
        assertThat(map(at(schemas, "CheckoutRequest", "properties")).keySet())
                .containsExactlyInAnyOrder("clientRequestId", "items", "statutoryClaim", "promoCode", "bundles");
        assertThat(at(schemas, "StatutoryClaimRequest", "additionalProperties")).isEqualTo(false);
        assertThat(at(schemas, "StatutoryClaimType", "enum"))
                .isEqualTo(List.of("SENIOR_CITIZEN", "PWD"));
        assertThat(map(at(schemas, "CheckoutItemRequest", "properties")).keySet())
                .containsExactlyInAnyOrder("productId", "quantity", "note", "modifierOptionIds");
        assertThat(at(schemas, "CheckoutItemRequest", "additionalProperties")).isEqualTo(false);
    }
    @Test
    void documentsTheTaskEightCheckoutAsAPublicPostWithTheWholeFailureContract() {
        Object checkout = at(document, "paths", "/api/public/v1/tables/{scene}/checkout", "post");
        assertThat(checkout).isNotNull();
        assertThat(at(checkout, "operationId")).isEqualTo("startCheckout");
        assertThat(at(checkout, "security")).isEqualTo(List.of());
        assertThat(map(at(document, "paths", "/api/public/v1/tables/{scene}/checkout")).keySet())
                .containsExactlyInAnyOrder("parameters", "post");
        assertThat(at(checkout, "requestBody", "required")).isEqualTo(true);
        assertThat(at(checkout, "requestBody", "content", "application/json", "schema", "$ref"))
                .isEqualTo("#/components/schemas/CheckoutRequest");
        assertThat(map(at(checkout, "responses")).keySet())
                .containsExactlyInAnyOrder("200", "201", "400", "404", "409", "422", "423", "429", "503");
        for (String status : List.of("200", "201")) {
            assertThat(at(checkout, "responses", status, "content", "application/json", "schema", "$ref"))
                    .isEqualTo("#/components/schemas/CheckoutStart");
            assertThat(at(checkout, "responses", status, "headers", "Cache-Control", "schema", "const"))
                    .isEqualTo("no-store");
        }
        assertThat(at(document, "components", "responses", "CheckoutUnavailable", "headers", "Retry-After"))
                .isNotNull();
        assertThat(at(document, "components", "responses", "CheckoutUnprocessable", "description").toString())
                .contains("never").contains("PayMongo");
    }

    @Test
    void checkoutStartCarriesTheTokenAndUrlAndNoSecretOrProviderPayload() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        assertThat(at(schemas, "CheckoutStart", "required")).isEqualTo(List.of(
                "state", "orderPublicId", "orderAccessToken", "checkoutUrl", "amountCentavos", "currency",
                "calculation"));
        assertThat(map(at(schemas, "CheckoutStart", "properties")).keySet()).containsExactly(
                "state", "orderPublicId", "orderAccessToken", "checkoutUrl", "amountCentavos", "currency",
                "calculation");
        assertThat(at(schemas, "CheckoutStart", "properties", "currency", "const")).isEqualTo("PHP");
        assertThat(at(schemas, "CheckoutStart", "properties", "amountCentavos", "$ref"))
                .isEqualTo("#/components/schemas/OrderCentavos");
        List<?> checkoutUrlVariants = (List<?>) at(schemas, "CheckoutStart", "properties", "checkoutUrl", "oneOf");
        String pattern = String.valueOf(map(checkoutUrlVariants.getFirst()).get("pattern"));
        assertThat("https://checkout.paymongo.com/cs_AbCdEf1234567890#a2V5").matches(pattern + ".*");
        assertThat(List.of("http://checkout.paymongo.com/x", "https://checkout.paymongo.com.evil.example/x",
                "https://evil.example/checkout.paymongo.com/x")).noneMatch(url -> url.matches(pattern + ".*"));
        assertThat(String.valueOf(at(schemas, "CheckoutStart", "properties", "orderAccessToken", "pattern")))
                .isEqualTo("^[A-Za-z0-9_-]{43}$");
        assertThat(at(schemas, "CheckoutState", "enum"))
                .isEqualTo(List.of("READY_FOR_PAYMENT", "AWAITING_VERIFICATION", "ORDER_CONFIRMED"));
        // Design D6: the diner sees the service charge line before paying, so the checkout calculation states the
        // rate, the charge and the amount due. Every hop between the API and the browser has to carry all three.
        assertThat(at(schemas, "CheckoutCalculation", "required")).asList()
                .contains("payableCentavos", "serviceChargeRateBasisPoints", "serviceChargeCentavos",
                        "amountDueCentavos");
        assertThat(map(at(schemas, "CheckoutStart", "properties")).keySet())
                .noneMatch(property -> property.toLowerCase().matches(".*(secret|credential|webhook|session|provider).*"));
    }

    @Test
    void documentsDiscountClaimReviewAndDecisionOperationsWithTheirPermissions() {
        Map<String, String> operations = Map.of(
                "get /api/staff/v1/discount-claims", "listDiscountClaims",
                "get /api/staff/v1/discount-claims/{claimId}", "getDiscountClaim",
                "post /api/staff/v1/discount-claims/{claimId}/verify", "verifyDiscountClaim",
                "post /api/staff/v1/discount-claims/{claimId}/reject", "rejectDiscountClaim");
        operations.forEach((route, operationId) -> {
            String[] parts = route.split(" ");
            Object operation = at(document, "paths", parts[1], parts[0]);
            assertThat(at(operation, "operationId")).isEqualTo(operationId);
            assertThat(at(operation, "security")).isEqualTo(List.of(Map.of("StaffBearer", List.of())));
            // Reading a claim and deciding it are two permissions; the counter holds both, which is what lets a
            // cashier take a senior's card without an administrator in the building.
            String permission = parts[0].equals("get") ? "DISCOUNT_CLAIM_READ" : "DISCOUNT_CLAIM_DECIDE";
            assertThat(String.valueOf(at(operation, "description"))).as(route)
                    .contains("Requires `" + permission + "` (`ADMIN`, `MANAGER`, `CASHIER`)");
            assertThat(map(at(operation, "responses")).keySet()).contains("200", "401", "403");
        });
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        assertThat(at(schemas, "StatutoryClaimStatus", "enum"))
                .isEqualTo(List.of("PENDING", "VERIFIED", "REJECTED", "CANCELLED"));
        assertThat(at(schemas, "VerifyDiscountClaimRequest", "additionalProperties")).isEqualTo(false);
        assertThat(at(schemas, "RejectDiscountClaimRequest", "additionalProperties")).isEqualTo(false);
        assertThat(map(at(schemas, "DiscountClaimSummary", "properties")).keySet())
                .contains("idReferenceMasked", "customerName", "payableCentavos")
                .doesNotContain("idReference");
    }

    @Test
    void documentsTokenProtectedExistingOrderPaymentStart() {
        Object operation = at(document, "paths", "/api/public/v1/orders/{publicId}/payment", "post");
        assertThat(at(operation, "operationId")).isEqualTo("startExistingOrderPayment");
        assertThat(at(operation, "security")).isEqualTo(List.of());
        assertThat(map(at(operation, "responses")).keySet())
                .containsExactlyInAnyOrder("200", "404", "409", "422", "423", "429", "503");
        assertThat(at(operation, "responses", "200", "content", "application/json", "schema", "$ref"))
                .isEqualTo("#/components/schemas/CheckoutStart");
        assertThat(at(document, "paths", "/api/public/v1/orders/{publicId}/payment", "parameters").toString())
                .contains("X-Order-Token");
    }

    @Test
    void documentsAdminOnlyPromotionLifecycleOperations() {
        Map<String, String> operations = Map.ofEntries(
                Map.entry("get /api/staff/v1/promotions", "listPromotions"),
                Map.entry("post /api/staff/v1/promotions", "createPromotion"),
                Map.entry("get /api/staff/v1/promotions/{promotionId}", "getPromotion"),
                Map.entry("put /api/staff/v1/promotions/{promotionId}", "updatePromotion"),
                Map.entry("post /api/staff/v1/promotions/{promotionId}/publish", "publishPromotion"),
                Map.entry("post /api/staff/v1/promotions/{promotionId}/pause", "pausePromotion"),
                Map.entry("post /api/staff/v1/promotions/{promotionId}/resume", "resumePromotion"),
                Map.entry("post /api/staff/v1/promotions/{promotionId}/archive", "archivePromotion"));

        operations.forEach((route, operationId) -> {
            String[] parts = route.split(" ");
            Object operation = at(document, "paths", parts[1], parts[0]);
            assertThat(operation).as(route).isNotNull();
            assertThat(at(operation, "operationId")).as(route).isEqualTo(operationId);
            assertThat(at(operation, "security")).as(route).isEqualTo(List.of(Map.of("StaffBearer", List.of())));
            assertThat(String.valueOf(at(operation, "description"))).as(route).contains("ADMIN");
            assertThat(map(at(operation, "responses")).keySet()).as(route).contains("401", "403");
        });
        assertThat(map(at(document, "paths", "/api/staff/v1/promotions", "get", "responses")).keySet())
                .contains("200", "400");
        assertThat(map(at(document, "paths", "/api/staff/v1/promotions", "post", "responses")).keySet())
                .contains("201", "400", "404", "409");
        assertThat(map(at(document, "paths", "/api/staff/v1/promotions/{promotionId}", "put", "responses"))
                .keySet()).contains("200", "400", "404", "409");
        for (String action : List.of("publish", "pause", "resume", "archive")) {
            assertThat(map(at(document, "paths", "/api/staff/v1/promotions/{promotionId}/" + action,
                    "post", "responses")).keySet()).contains("200", "400", "404", "409");
        }
    }

    @Test
    void promotionSchemasAreStrictAndUseCentavosBasisPointsAndDerivedStatus() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        for (String name : List.of("CreatePromotionRequest", "UpdatePromotionRequest", "PromotionVersionRequest",
                "PromotionRewardRequest", "PromotionTargetRequest", "PromotionScheduleRequest",
                "PromotionUsageLimitsRequest", "PromotionComplianceRequest")) {
            assertThat(at(schemas, name, "additionalProperties")).as(name).isEqualTo(false);
        }
        assertThat(at(schemas, "CreatePromotionRequest", "required")).asList().contains(
                "name", "type", "activation", "stacking", "priority", "startsAt", "endsAt",
                "minimumSpendCentavos", "reward", "includeAddOns", "targets", "schedules", "usageLimits",
                "compliance");
        assertThat(at(schemas, "UpdatePromotionRequest", "required")).asList().contains("expectedVersion");
        assertThat(at(schemas, "PromotionVersionRequest", "required")).isEqualTo(List.of("expectedVersion"));
        assertThat(at(schemas, "PromotionRewardRequest", "properties", "percentageBasisPoints", "minimum"))
                .isEqualTo(1);
        assertThat(at(schemas, "PromotionRewardRequest", "properties", "percentageBasisPoints", "maximum"))
                .isEqualTo(10000);
        for (String property : List.of("fixedDiscountCentavos", "maximumDiscountCentavos")) {
            assertThat(String.valueOf(at(schemas, "PromotionRewardRequest", "properties", property)))
                    .contains("Centavos").contains("null");
        }
        assertThat(String.valueOf(at(schemas, "CreatePromotionRequest", "properties", "code", "type")))
                .contains("string").contains("null");
        assertThat(at(schemas, "PromotionStatus", "enum"))
                .isEqualTo(List.of("DRAFT", "SCHEDULED", "ACTIVE", "PAUSED", "ENDED", "LIMIT_REACHED"));
        assertThat(at(schemas, "Promotion", "required")).asList().contains(
                "id", "name", "lifecycle", "status", "type", "activation", "stacking", "priority",
                "startsAt", "endsAt", "minimumSpendCentavos", "reward", "includeAddOns", "targets",
                "schedules", "usageLimits", "usage", "compliance", "currentRevision", "version",
                "createdAt", "updatedAt");
        assertThat(map(at(schemas, "Promotion", "properties")).keySet())
                .doesNotContain("restaurantId", "tenantId", "normalizedCode");
    }

    @Test
    void documentsTheRestaurantSettingsOperationsForAdminsOnly() {
        Map<String, String> operations = Map.of(
                "get /api/staff/v1/settings", "getRestaurantSettings",
                "put /api/staff/v1/settings", "updateRestaurantSettings",
                "post /api/staff/v1/settings/ordering/pause", "pauseOrdering",
                "post /api/staff/v1/settings/ordering/resume", "resumeOrdering");

        operations.forEach((route, operationId) -> {
            String[] parts = route.split(" ");
            Object operation = at(document, "paths", parts[1], parts[0]);
            assertThat(operation).as(route).isNotNull();
            assertThat(at(operation, "operationId")).as(route).isEqualTo(operationId);
            assertThat(at(operation, "security")).as(route).isEqualTo(List.of(Map.of("StaffBearer", List.of())));
            assertThat(String.valueOf(at(operation, "description"))).as(route).contains("ADMIN");
            assertThat(map(at(operation, "responses")).keySet()).as(route).contains("401", "403", "404", "429");
            assertThat(at(operation, "responses", "200", "headers", "Cache-Control", "schema", "const")).as(route)
                    .isEqualTo("no-store");
            assertThat(at(operation, "tags")).as(route).isEqualTo(List.of("Restaurant Settings"));
        });
        assertThat(map(at(document, "paths", "/api/staff/v1/settings", "put", "responses")).keySet())
                .contains("200", "400", "409");
        assertThat(at(document, "paths", "/api/staff/v1/settings", "put", "requestBody", "content",
                "application/json", "schema", "$ref")).isEqualTo("#/components/schemas/RestaurantSettingsRequest");
        // The switch has its own operations, so a stale settings form can never resume ordering by being saved.
        assertThat(map(at(document, "components", "schemas", "RestaurantSettingsRequest", "properties")).keySet())
                .doesNotContain("acceptingOrders", "ordering", "slug");
        assertThat(String.valueOf(at(document, "tags").toString())).contains("Restaurant Settings");
    }

    @Test
    void settingsSchemasAreStrictAndCarryNoSecretOrInternalIdentity() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        for (String name : List.of("RestaurantSettingsRequest", "OpeningHourRequest", "PauseOrderingRequest")) {
            assertThat(at(schemas, name, "additionalProperties")).as(name).isEqualTo(false);
        }
        // tax is required because the document is a whole-document replace: exempting it would leave the TIN, the
        // permit and the series text unclearable.
        assertThat(at(schemas, "RestaurantSettingsRequest", "required"))
                .isEqualTo(List.of("name", "openingHours", "tax"));
        assertThat(at(schemas, "RestaurantSettingsRequest", "properties", "openingHours", "maxItems"))
                .isEqualTo(14);
        assertThat(at(schemas, "PauseOrderingRequest", "properties", "note", "maxLength")).isEqualTo(140);
        assertThat(at(schemas, "OpeningHourRequest", "required"))
                .isEqualTo(List.of("dayOfWeek", "opensAt", "closesAt"));
        String closes = String.valueOf(at(schemas, "OpeningHourRequest", "properties", "closesAt", "pattern"));
        assertThat("24:00").matches(closes);
        assertThat(List.of("24:01", "25:00", "9:00", "11:60")).noneMatch(text -> text.matches(closes));
        assertThat("23:59").matches(String.valueOf(at(schemas, "OpeningHourRequest", "properties", "opensAt",
                "pattern")));
        assertThat("24:00").doesNotMatch(String.valueOf(at(schemas, "OpeningHourRequest", "properties", "opensAt",
                "pattern")));
        // tax is required now that the server returns it: the GET always carries a populated block, so a client
        // round-trips it into the replace unchanged.
        assertThat(at(schemas, "RestaurantSettings", "required")).isEqualTo(List.of("name", "slug", "logoImageId",
                "openingHours", "timeZone", "openNow", "paymentMethods", "ordering", "orderingMode",
                "serviceChargeRateBasisPoints", "tax", "privacy", "updatedAt"));
        assertThat(map(at(schemas, "RestaurantSettings", "properties")).keySet())
                .containsExactlyInAnyOrder("name", "slug", "logoImageId", "openingHours", "timeZone", "openNow",
                        "paymentMethods", "ordering", "orderingMode", "serviceChargeRateBasisPoints", "updatedAt",
                        "tax", "privacy")
                .noneMatch(property -> property.toLowerCase()
                        .matches(".*(key|bucket|secret|credential|hash|token|restaurantid|tenant).*"));
        assertThat(at(schemas, "RestaurantSettings", "properties", "timeZone", "const")).isEqualTo("Asia/Manila");
        assertThat(at(schemas, "OrderingState", "required"))
                .isEqualTo(List.of("acceptingOrders", "pausedAt", "note", "updatedAt"));
        assertThat(at(schemas, "PaymentMethodSettings", "required"))
                .isEqualTo(List.of("supported", "selected", "effective"));
        assertThat(at(schemas, "PaymentMethodName", "enum")).isEqualTo(List.of("card", "gcash", "paymaya", "qrph"));
    }

    @Test
    void theDinersMenuPublishesTheOrderingSwitchTheLogoAndTodaysHoursOnly() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        assertThat(at(schemas, "PublicOrdering", "required")).isEqualTo(List.of("acceptingOrders", "message"));
        assertThat(at(schemas, "PublicHours", "required")).isEqualTo(List.of("timeZone", "openNow", "today"));
        assertThat(at(schemas, "PublicHours", "properties", "timeZone", "const")).isEqualTo("Asia/Manila");
        assertThat(at(schemas, "PublicHours", "properties", "today", "maxItems")).as("today, not the week")
                .isEqualTo(2);
        assertThat(at(schemas, "OpeningWindow", "required")).isEqualTo(List.of("opensAt", "closesAt"));
        assertThat(map(at(schemas, "OpeningWindow", "properties")).keySet())
                .as("a diner needs no weekday for today's hours").containsExactly("opensAt", "closesAt");
        String logoPattern = String.valueOf(at(schemas, "PublicRestaurant", "properties", "logoUrl", "pattern"));
        assertThat(logoPattern).startsWith("^/api/public/v1/tables/");
        assertThat("/api/public/v1/tables/" + "a".repeat(32)
                + "/product-images/0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90").matches(logoPattern);
        assertThat(List.of("/api/public/v1/product-images/0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90",
                "https://cdn.example/logo.png")).noneMatch(url -> url.matches(logoPattern));
        assertThat(String.valueOf(at(schemas, "PublicHours", "description")))
                .as("the contract says hours never stop ordering").contains("pauses");
    }

    @Test
    void thePausedRefusalIsDeclaredOnTheThreeRoutesThatAdvanceTheMoneyPathAndNowhereElse() {
        for (String route : List.of("/api/public/v1/tables/{scene}/checkout", "/api/public/v1/tables/{scene}/quote",
                "/api/public/v1/orders/{publicId}/payment")) {
            Object responses = at(document, "paths", route, "post", "responses");
            assertThat(map(responses).keySet()).as(route).contains("423");
            assertThat(String.valueOf(at(responses, "423", "$ref"))).as(route)
                    .isEqualTo("#/components/responses/OrderingPaused");
        }
        // The menu's own 423 means this chair's ordering switch is off, which is a different failure.
        assertThat(at(document, "paths", "/api/public/v1/tables/{scene}/menu", "get", "responses", "423", "$ref"))
                .isNotEqualTo("#/components/responses/OrderingPaused");
        assertThat(map(at(document, "paths", "/api/public/v1/orders/{publicId}", "get", "responses")).keySet())
                .as("reading an order's status is never refused by a pause").doesNotContain("423");
        for (String webhook : List.of("/api/webhooks/paymongo/test", "/api/webhooks/paymongo/live")) {
            assertThat(map(at(document, "paths", webhook, "post", "responses")).keySet()).as(webhook)
                    .doesNotContain("423");
        }
        String description = String.valueOf(at(document, "components", "responses", "OrderingPaused",
                "description"));
        assertThat(description).contains("urn:quickdish:problem:ordering-paused").contains("menu is still readable")
                .contains("nothing was created");
        assertThat(at(document, "components", "responses", "OrderingPaused", "content",
                "application/problem+json", "schema", "$ref")).isEqualTo("#/components/schemas/Problem");
        assertThat(String.valueOf(at(document, "components", "schemas", "Problem", "properties", "type",
                "description"))).contains("ordering-paused");
    }

    @Test
    void documentsTheStaffManagementOperationsForAdminsOnly() {
        Map<String, String> operations = Map.of(
                "get /api/staff/v1/staff", "listStaff",
                "post /api/staff/v1/staff", "inviteStaff",
                "get /api/staff/v1/staff/{staffId}", "getStaffMember",
                "post /api/staff/v1/staff/{staffId}/invitation", "resendStaffInvitation",
                "put /api/staff/v1/staff/{staffId}/roles", "setStaffRoles",
                "post /api/staff/v1/staff/{staffId}/deactivate", "deactivateStaff",
                "post /api/staff/v1/staff/{staffId}/reactivate", "reactivateStaff",
                "post /api/staff/v1/staff/{staffId}/password-reset", "sendStaffPasswordReset");

        operations.forEach((route, operationId) -> {
            String[] parts = route.split(" ");
            Object operation = at(document, "paths", parts[1], parts[0]);
            assertThat(operation).as(route).isNotNull();
            assertThat(at(operation, "operationId")).as(route).isEqualTo(operationId);
            assertThat(at(operation, "security")).as(route).isEqualTo(List.of(Map.of("StaffBearer", List.of())));
            assertThat(at(operation, "tags")).as(route).isEqualTo(List.of("Staff Management"));
            assertThat(String.valueOf(at(operation, "description"))).as(route).contains("ADMIN");
            assertThat(map(at(operation, "responses")).keySet()).as(route)
                    .contains("400", "401", "403", "404", "429");
        });
        assertThat(map(at(document, "paths", "/api/staff/v1/staff", "post", "responses")).keySet())
                .contains("201", "409");
        assertThat(map(at(document, "paths", "/api/staff/v1/staff", "post", "responses", "201", "headers"))
                .keySet()).contains("Location", "Cache-Control");
        for (String route : List.of("/api/staff/v1/staff/{staffId}/invitation",
                "/api/staff/v1/staff/{staffId}/deactivate", "/api/staff/v1/staff/{staffId}/reactivate",
                "/api/staff/v1/staff/{staffId}/password-reset")) {
            assertThat(map(at(document, "paths", route, "post", "responses")).keySet()).as(route)
                    .contains("200", "409");
            assertThat(at(document, "paths", route, "post", "responses", "200", "headers", "Cache-Control",
                    "schema", "const")).as(route).isEqualTo("no-store");
            assertThat(at(document, "paths", route, "post", "requestBody")).as("%s takes no body", route).isNull();
        }
        assertThat(map(at(document, "paths", "/api/staff/v1/staff/{staffId}/roles", "put", "responses")).keySet())
                .contains("200", "409");
        assertThat(at(document, "paths", "/api/staff/v1/staff/{staffId}/roles", "put", "requestBody", "content",
                "application/json", "schema", "$ref")).isEqualTo("#/components/schemas/StaffRolesRequest");
    }

    @Test
    void documentsTheThreeAnonymousCredentialOperationsWithNoSecurityAndNoSessionInTheAnswer() {
        Map<String, String> operations = Map.of(
                "/api/staff/v1/auth/invitation/accept", "acceptStaffInvitation",
                "/api/staff/v1/auth/password-reset", "requestStaffPasswordReset",
                "/api/staff/v1/auth/password-reset/confirm", "confirmStaffPasswordReset");

        operations.forEach((route, operationId) -> {
            Object operation = at(document, "paths", route, "post");
            assertThat(operation).as(route).isNotNull();
            assertThat(at(operation, "operationId")).as(route).isEqualTo(operationId);
            // A person who holds a mailed link has no session, so there is nothing to authenticate with.
            assertThat(at(operation, "security")).as(route).isEqualTo(List.of());
            assertThat(at(operation, "tags")).as(route).isEqualTo(List.of("Staff Auth"));
            assertThat(map(at(operation, "responses")).keySet()).as(route).contains("400", "429");
            assertThat(map(at(operation, "responses")).keySet()).as("no answer carries a session")
                    .doesNotContain("200");
        });
        for (String route : List.of("/api/staff/v1/auth/invitation/accept",
                "/api/staff/v1/auth/password-reset/confirm")) {
            assertThat(map(at(document, "paths", route, "post", "responses")).keySet()).as(route)
                    .contains("204", "401");
            assertThat(at(document, "paths", route, "post", "responses", "401", "$ref")).as(route)
                    .isEqualTo("#/components/responses/StaffCredentialLinkInvalid");
        }
        assertThat(map(at(document, "paths", "/api/staff/v1/auth/password-reset", "post", "responses")).keySet())
                .as("asking for a link never says whether one was sent")
                .containsExactlyInAnyOrder("202", "400", "429");
        String reset = String.valueOf(at(document, "paths", "/api/staff/v1/auth/password-reset", "post",
                "description"));
        assertThat(reset).contains("202").contains("never be used to find out which");
    }

    @Test
    void staffManagementSchemasCarryNoSecretAndKeepTheirCredentialFieldsWriteOnly() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        assertThat(at(schemas, "StaffMember", "required")).isEqualTo(List.of("id", "email", "displayName",
                "roles", "status", "inviteExpiresAt", "createdAt", "updatedAt"));
        assertThat(map(at(schemas, "StaffMember", "properties")).keySet())
                .containsExactlyInAnyOrder("id", "email", "displayName", "roles", "status", "inviteExpiresAt",
                        "createdAt", "updatedAt")
                .noneMatch(property -> property.toLowerCase()
                        .matches(".*(password|hash|token|digest|secret|credential|restaurantid|tenant).*"));
        assertThat(at(schemas, "StaffMemberStatus", "enum"))
                .isEqualTo(List.of("INVITED", "ACTIVE", "DEACTIVATED"));
        // The four roles of the matrix, in the order the console lists them: most authority first.
        assertThat(at(schemas, "StaffRoleName", "enum"))
                .isEqualTo(List.of("ADMIN", "MANAGER", "CASHIER", "KITCHEN"));
        assertThat(at(schemas, "StaffMemberPage", "properties", "size", "maximum")).isEqualTo(100);
        for (String name : List.of("StaffInviteRequest", "StaffRolesRequest", "StaffInvitationAcceptRequest",
                "StaffPasswordResetRequest", "StaffPasswordResetConfirmRequest")) {
            assertThat(at(schemas, name, "additionalProperties")).as(name).isEqualTo(false);
        }
        for (String name : List.of("StaffInvitationAcceptRequest", "StaffPasswordResetConfirmRequest")) {
            assertThat(at(schemas, name, "properties", "token", "writeOnly")).as(name).isEqualTo(true);
            assertThat(at(schemas, name, "properties", "password", "writeOnly")).as(name).isEqualTo(true);
            assertThat(at(schemas, name, "properties", "token", "pattern")).as(name)
                    .isEqualTo("^[A-Za-z0-9_-]{43}$");
            assertThat(at(schemas, name, "properties", "password", "minLength")).as(name).isEqualTo(12);
        }
    }

    @Test
    void theStaffManagementTagNamesEveryProblemCodeAClientBranchesOn() {
        List<?> tags = (List<?>) document.get("tags");
        Object staffManagement = tags.stream().filter(tag -> "Staff Management".equals(at(tag, "name")))
                .findFirst().orElseThrow();
        String description = String.valueOf(at(staffManagement, "description"));

        assertThat(description).contains("ADMIN");
        for (String code : List.of("staff-email-taken", "staff-last-admin", "staff-self-change",
                "staff-invite-not-pending", "staff-member-deactivated", "staff-invitation-invalid",
                "staff-reset-invalid", "session-ended")) {
            assertThat(description).as(code).contains(code);
        }
        String conflict = String.valueOf(at(document, "components", "responses", "StaffConflict", "description"));
        for (String code : List.of("staff-email-taken", "staff-last-admin", "staff-self-change",
                "staff-invite-not-pending", "staff-member-deactivated")) {
            assertThat(conflict).as(code).contains(code);
        }
        String linkInvalid = String.valueOf(at(document, "components", "responses", "StaffCredentialLinkInvalid",
                "description"));
        assertThat(linkInvalid).contains("staff-invitation-invalid").contains("staff-reset-invalid")
                .contains("same");
        assertThat(String.valueOf(at(document, "components", "schemas", "Problem", "properties", "type",
                "description"))).as("the Problem schema tells a client to branch on the type at all")
                .contains("Branch on");
    }

    @Test
    void documentsTheTabOperationsWithTheirAccessAndTheirSchemasCarryNoCapability() {
        Map<String, String> diner = Map.of(
                "post /api/public/v1/tables/{scene}/tab", "openOrJoinTab",
                "post /api/public/v1/tables/{scene}/rounds", "addRound",
                "get /api/public/v1/tabs/{publicId}", "getTab",
                "post /api/public/v1/tabs/{publicId}/splits", "createSplit",
                "post /api/public/v1/tabs/{publicId}/splits/{splitId}/cancel", "cancelSplit",
                "post /api/public/v1/tabs/{publicId}/shares/{shareId}/payment", "startSharePayment",
                "get /api/public/v1/tabs/{publicId}/shares/{shareId}/receipt", "getShareReceipt");
        diner.forEach((route, operationId) -> {
            String[] parts = route.split(" ");
            Object operation = at(document, "paths", parts[1], parts[0]);
            assertThat(operation).as(route).isNotNull();
            assertThat(at(operation, "operationId")).as(route).isEqualTo(operationId);
            // Public by design: the chair's QR and then the tab token are the capability, never a bearer token.
            assertThat(at(operation, "security")).as(route).isEqualTo(List.of());
            assertThat(at(operation, "tags")).as(route).isEqualTo(List.of("Tabs"));
            assertThat(map(at(operation, "responses")).keySet()).as(route).contains("404", "429");
        });
        Map<String, String> staff = Map.ofEntries(
                Map.entry("get /api/staff/v1/tabs", "listStaffTabs"),
                Map.entry("get /api/staff/v1/tabs/{tabId}", "getStaffTab"),
                Map.entry("post /api/staff/v1/tabs", "openStaffTab"),
                Map.entry("post /api/staff/v1/tabs/{tabId}/rounds", "addStaffTabRound"),
                Map.entry("post /api/staff/v1/tabs/{tabId}/splits", "createStaffTabSplit"),
                Map.entry("post /api/staff/v1/tabs/{tabId}/close", "closeTab"),
                Map.entry("post /api/staff/v1/tabs/{tabId}/move", "moveTab"),
                Map.entry("post /api/staff/v1/tabs/{tabId}/shares/{shareId}/void", "voidShare"),
                Map.entry("post /api/staff/v1/tabs/{tabId}/shares/{shareId}/refunds", "refundShare"),
                Map.entry("get /api/staff/v1/tabs/{tabId}/shares/{shareId}/receipt", "getStaffShareReceipt"));
        // Reading a bill, closing it and moving it are the counter's work; voiding a share and refunding one are
        // a manager's, or a cashier's with a manager standing there.
        staff.forEach((route, operationId) -> {
            String[] parts = route.split(" ");
            Object operation = at(document, "paths", parts[1], parts[0]);
            assertThat(operation).as(route).isNotNull();
            assertThat(at(operation, "operationId")).as(route).isEqualTo(operationId);
            assertThat(at(operation, "security")).as(route).isEqualTo(List.of(Map.of("StaffBearer", List.of())));
            assertThat(String.valueOf(at(operation, "description"))).as(route)
                    .contains("Requires `" + TAB_PERMISSIONS.get(route) + "`");
            assertThat(map(at(operation, "responses")).keySet()).as(route).contains("401", "403", "404", "429");
            assertThat(at(operation, "responses", "200", "headers", "Cache-Control", "schema", "const")).as(route)
                    .isEqualTo("no-store");
        });

        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        // The token is handed over once, by the operation that opens or joins the tab, and never read back.
        for (String name : List.of("Tab", "TabRound", "TabSplit", "TabShare", "StaffTabSummary", "StaffTabRound",
                "TabShareCheckoutStart", "CreateSplitRequest", "TabSplitAssignment", "CloseTabRequest",
                "MoveTabRequest", "VoidShareRequest", "OpenTabRequest", "StaffTabRoundRequest")) {
            assertThat(at(schemas, name, "additionalProperties")).as(name).isEqualTo(false);
            assertThat(map(at(schemas, name, "properties")).keySet()).as(name).noneMatch(property -> property
                    .toLowerCase().matches(".*(key|bucket|secret|credential|hash|tabtoken|accesstoken|scene"
                            + "|restaurantid|tenant|customername).*"));
        }
        assertThat(map(at(schemas, "TabSession", "properties")).keySet()).containsExactlyInAnyOrder("tabToken", "tab");
        assertThat(String.valueOf(at(schemas, "TabSession", "properties", "tabToken", "pattern")))
                .isEqualTo("^[A-Za-z0-9_-]{32}$");
        // A diner's share shows which of the two lawful discounts it was given, and never the claim holder's name.
        assertThat(map(at(schemas, "TabShare", "properties")).keySet())
                .contains("merchantDiscountCentavos", "statutoryDiscountCentavos")
                .doesNotContain("customerName", "idReference");
        // The staff payloads are the summary composed with what the console needs; neither half carries the token.
        for (String name : List.of("StaffTabDetail", "StaffTabShare")) {
            List<?> composed = (List<?>) at(schemas, name, "allOf");
            assertThat(map(at(composed.get(1), "properties")).keySet()).as(name).noneMatch(property -> property
                    .toLowerCase().matches(".*(tabtoken|accesstoken|hash|secret|credential|customername).*"));
        }
        // A by-item plan names a round by its public id and a line by its orderItemId, so the console cannot
        // build one unless both are required of every staff round.
        assertThat((List<Object>) at(schemas, "StaffTabRound", "required")).contains("publicId", "lines");
        assertThat(at(schemas, "StaffTabRound", "properties", "lines", "items", "$ref"))
                .isEqualTo("#/components/schemas/TabRoundItem");
        assertThat(at(schemas, "StaffTabRound", "properties", "lines", "maxItems")).isEqualTo(200);
        // What a member of staff may send: no price, no amount, no total, and no claim on a round.
        assertThat((List<Object>) at(schemas, "OpenTabRequest", "required"))
                .containsExactly("clientRequestId", "tableId");
        assertThat((List<Object>) at(schemas, "StaffTabRoundRequest", "required"))
                .containsExactly("clientRequestId", "items");
        assertThat(map(at(schemas, "StaffTabRoundRequest", "properties")).keySet())
                .containsExactlyInAnyOrder("clientRequestId", "items", "bundles", "promoCode");
        assertThat(at(schemas, "TabStatus", "enum")).isEqualTo(List.of("OPEN", "SETTLING", "CLOSED"));
        assertThat(at(schemas, "TabShareStatus", "enum")).isEqualTo(List.of("PLANNED", "PAYING", "PAID", "VOID"));
        assertThat(at(schemas, "TabSplitMode", "enum")).isEqualTo(List.of("FULL", "EVEN", "ITEMS", "SEATS"));
        assertThat(at(schemas, "OrderingMode", "enum")).isEqualTo(List.of("PAY_PER_ORDER", "TABLE_TAB"));
        // The evidence fields a claim submits are write-only, as the order path's already are.
        assertThat(at(schemas, "TabShareClaimRequest", "properties", "customerName", "writeOnly")).isEqualTo(true);
        assertThat(at(schemas, "TabShareClaimRequest", "properties", "idReference", "writeOnly")).isEqualTo(true);
        // Omitting the mode leaves it alone, which is what makes the dangerous transition impossible by omission.
        assertThat((List<Object>) at(schemas, "RestaurantSettingsRequest", "required"))
                .doesNotContain("orderingMode");
        assertThat(String.valueOf(at(schemas, "RestaurantSettingsRequest", "properties", "orderingMode",
                "description"))).contains("unchanged");
        assertThat(String.valueOf(at(document, "tags").toString())).contains("tab-mode-change-blocked");
    }

    /**
     * The trail the console reads is the trail the server writes. The console's label map is typed over the
     * contract's enum, so a name in {@link AuditEvent} that the contract omits would be an event the staff
     * screen could never render, and one the contract declares that Java does not would be a label for nothing.
     */
    @Test
    void theContractDeclaresExactlyTheAuditEventsTheServerCanWrite() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));

        List<Object> declared = (List<Object>) at(schemas, "AuditEventName", "enum");

        assertThat(declared)
                .containsExactlyInAnyOrderElementsOf(Stream.of(AuditEvent.values()).map(Enum::name).toList());
        assertThat(declared)
                .contains("TAB_OPENED_BY_STAFF", "TAB_ROUND_ADDED_BY_STAFF", "TAB_SPLIT_PREPARED_BY_STAFF");
    }

    @Test
    void everyLocalReferenceResolves() throws IOException {
        List<String> unresolved = new ArrayList<>();
        for (String line : Files.readAllLines(CONTRACT)) {
            Matcher matcher = REF.matcher(line);
            if (matcher.matches()) {
                Object target = document;
                for (String part : matcher.group(1).split("/")) {
                    target = target instanceof Map<?, ?> m ? m.get(part) : null;
                }
                if (target == null) {
                    unresolved.add(matcher.group(1));
                }
            }
        }
        assertThat(unresolved).isEmpty();
    }

    @Test
    void responseSchemasNeverDeclareASecretField() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        for (String name : List.of("Restaurant", "StaffAccount", "PaymentCredentialsStatus")) {
            Object properties = map(schemas.get(name)).get("properties");
            assertThat(map(properties).keySet())
                    .as(name)
                    .noneMatch(property -> property.toLowerCase().matches(
                            ".*(password|hash|secretkey|webhooksecret|operatorkey).*") && !property.endsWith("Configured"));
        }
    }

    @Test
    void secretRequestFieldsAreWriteOnly() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));

        assertThat(at(schemas, "InitialAdmin", "properties", "password", "writeOnly")).isEqualTo(true);
        assertThat(at(schemas, "PaymentCredentialsRequest", "properties", "secretKey", "writeOnly")).isEqualTo(true);
        assertThat(at(schemas, "PaymentCredentialsRequest", "properties", "webhookSecret", "writeOnly"))
                .isEqualTo(true);
    }

    @Test
    void documentsTheTaskNineWebhookRoutesAsPublicSignedPostsOnly() {
        for (String environment : List.of("test", "live")) {
            String path = "/api/webhooks/paymongo/" + environment;
            Object route = at(document, "paths", path);
            assertThat(route).as(path).isNotNull();
            assertThat(map(route).keySet()).as(path).containsExactly("post");
            Object operation = at(route, "post");
            assertThat(at(operation, "operationId")).isEqualTo(
                    environment.equals("test") ? "receivePaymongoTestWebhook" : "receivePaymongoLiveWebhook");
            // Public by design: PayMongo carries no bearer token; the signature header is the credential.
            assertThat(at(operation, "security")).isEqualTo(List.of());
            assertThat(at(operation, "parameters")).isEqualTo(
                    List.of(Map.of("$ref", "#/components/parameters/PaymongoSignature")));
            assertThat(map(at(operation, "responses")).keySet()).containsExactlyInAnyOrder("200", "401", "413");
        }
        Object testDescription = at(document, "paths", "/api/webhooks/paymongo/test", "post", "description");
        assertThat(String.valueOf(testDescription)).contains("five minutes")
                .contains("checkout_session.payment.paid").contains("settles it once").contains("inbox");
        assertThat(String.valueOf(at(document, "paths", "/api/webhooks/paymongo/test", "post", "description")))
                .contains("`te`");
        assertThat(String.valueOf(at(document, "paths", "/api/webhooks/paymongo/live", "post", "description")))
                .contains("`li`");
        Object signature = at(document, "components", "parameters", "PaymongoSignature");
        assertThat(at(signature, "name")).isEqualTo("Paymongo-Signature");
        assertThat(at(signature, "in")).isEqualTo("header");
        assertThat(at(signature, "required")).isEqualTo(true);
    }

    @Test
    void webhookAnswersCarryNothingFromThePayloadAndEveryFailureIsOneProblem() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        assertThat(at(schemas, "WebhookAcknowledgement", "additionalProperties")).isEqualTo(false);
        assertThat(at(schemas, "WebhookAcknowledgement", "required")).isEqualTo(List.of("status"));
        assertThat(at(schemas, "WebhookAcknowledgement", "properties", "status", "enum"))
                .isEqualTo(List.of("accepted", "duplicate", "ignored"));
        for (String response : List.of("WebhookUnverified", "WebhookTooLarge")) {
            assertThat(at(document, "components", "responses", response, "content", "application/problem+json",
                    "schema", "$ref")).isEqualTo("#/components/schemas/Problem");
        }
        assertThat(at(document, "components", "responses", "WebhookAcknowledged", "content", "application/json",
                "schema", "$ref")).isEqualTo("#/components/schemas/WebhookAcknowledgement");
        // The envelope is documented as PayMongo's shape: unknown fields are allowed and the ids keep their formats.
        assertThat(at(schemas, "PayMongoWebhookEvent", "additionalProperties")).isEqualTo(true);
        assertThat(at(schemas, "PayMongoWebhookEvent", "properties", "data", "properties", "id", "pattern"))
                .isEqualTo("^evt_[A-Za-z0-9_]{8,100}$");
    }

    @Test
    void documentsTheTaskTenKitchenAndStaffQueryOperationsWithTheirRoles() {
        Map<String, String> operations = Map.of(
                "get /api/staff/v1/kitchen/orders", "listKitchenOrders",
                "post /api/staff/v1/kitchen/orders/{orderId}/transitions", "transitionKitchenOrder",
                "get /api/staff/v1/kitchen/events", "streamKitchenEvents",
                "get /api/staff/v1/orders", "listStaffOrders",
                "get /api/staff/v1/orders/{orderId}", "getStaffOrder",
                "get /api/staff/v1/payments", "listStaffPayments");
        operations.forEach((route, operationId) -> {
            String[] parts = route.split(" ");
            Object operation = at(document, "paths", parts[1], parts[0]);
            assertThat(operation).as(route).isNotNull();
            assertThat(at(operation, "operationId")).as(route).isEqualTo(operationId);
            assertThat(at(operation, "security")).as(route).isEqualTo(List.of(Map.of("StaffBearer", List.of())));
            assertThat(map(at(operation, "responses")).keySet()).as(route).contains("401", "403");
            // The board is one permission the kitchen holds; the order list is another the kitchen also holds;
            // the payments list is the counter's. No route here is named by a role.
            String permission = route.contains("/kitchen/") ? "KITCHEN_BOARD"
                    : route.contains("/payments") ? "PAYMENT_READ" : "ORDER_READ";
            assertThat(String.valueOf(at(operation, "description"))).as(route)
                    .contains("Requires `" + permission + "`");
        });
        assertThat(map(at(document, "paths", "/api/staff/v1/kitchen/orders/{orderId}/transitions", "post",
                "responses")).keySet()).contains("200", "400", "404", "409");
        assertThat(map(at(document, "paths", "/api/staff/v1/kitchen/events", "get", "responses")).keySet())
                .contains("200", "429");
        for (String list : List.of("/api/staff/v1/orders", "/api/staff/v1/payments")) {
            Object parameters = at(document, "paths", list, "get", "parameters");
            assertThat(String.valueOf(parameters)).contains("#/components/parameters/Page")
                    .contains("#/components/parameters/PageSize").contains("#/components/parameters/From")
                    .contains("#/components/parameters/To").contains("status");
            if (list.toString().contains("payments")) {
                assertThat(String.valueOf(parameters)).contains("group").contains("query");
            }
            assertThat(at(document, "paths", list, "get", "responses", "200", "headers", "Cache-Control", "schema",
                    "const")).isEqualTo("no-store");
        }
        assertThat(at(document, "components", "parameters", "PageSize", "schema", "maximum")).isEqualTo(100);
    }

    @Test
    void theKitchenStreamIsDocumentedAsServerSentEventsWithTheExactEventFields() {
        Object ok = at(document, "paths", "/api/staff/v1/kitchen/events", "get", "responses", "200");
        assertThat(map(at(ok, "content")).keySet()).containsExactly("text/event-stream");
        assertThat(at(ok, "content", "text/event-stream", "schema", "$ref"))
                .isEqualTo("#/components/schemas/KitchenEvent");
        String description = String.valueOf(at(document, "paths", "/api/staff/v1/kitchen/events", "get",
                "description"));
        assertThat(description).contains("snapshot-required").contains("heartbeat").contains("Last-Event-ID")
                .contains("single API replica");
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        assertThat(map(at(schemas, "KitchenEvent", "properties")).keySet()).containsExactlyInAnyOrder(
                "eventId", "type", "orderId", "orderNumber", "tableNumber", "status", "version", "occurredAt");
        assertThat((List<Object>) at(schemas, "KitchenEvent", "required")).containsExactlyInAnyOrder(
                "eventId", "type", "orderId", "orderNumber", "tableNumber", "status", "version", "occurredAt");
        assertThat(at(schemas, "KitchenEvent", "properties", "type", "enum"))
                .isEqualTo(List.of("snapshot-required", "order-released", "order-status-changed", "order-amended"));
    }

    @Test
    void theTransitionRequestIsTheDocumentedPairPlusTheTicketItMovesAndNothingElse() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        assertThat(at(schemas, "TransitionRequest", "additionalProperties")).isEqualTo(false);
        assertThat(at(schemas, "TransitionRequest", "required")).isEqualTo(List.of("expectedVersion", "targetStatus"));
        // stationId is optional, and deliberately not required: an order with one ticket names none, which is
        // the body every client written before tickets existed already sends.
        assertThat(map(at(schemas, "TransitionRequest", "properties")).keySet())
                .containsExactlyInAnyOrder("expectedVersion", "targetStatus", "stationId");
        assertThat(at(schemas, "TransitionRequest", "properties", "stationId", "format")).isEqualTo("uuid");
        assertThat(String.valueOf(at(schemas, "TransitionRequest", "properties", "stationId", "description")))
                .contains("ticket-required");
    }

    @Test
    void staffReadSchemasLeakNoCredentialTokenOrCheckoutDetail() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        for (String name : List.of("KitchenOrder", "KitchenOrderItem", "StaffOrderSummary", "StaffOrderDetail",
                "StaffPayment", "KitchenEvent")) {
            assertThat(map(at(schemas, name, "properties")).keySet()).as(name).noneMatch(property -> property
                    .toLowerCase().matches(".*(token|hash|secret|password|credential|checkout|payload|signature"
                            + "|restaurantid|publicid).*"));
        }
        assertThat(map(at(schemas, "StaffPayment", "properties")).keySet()).containsExactlyInAnyOrder(
                "id", "orderId", "orderNumber", "tableNumber", "chairNumber", "restaurantName", "provider", "environment",
                "status", "amountCentavos", "currency", "paymentMethod", "providerSessionId", "providerPaymentId",
                "paidAt", "reconciliationCode", "lastFailureCode", "createdAt", "updatedAt", "refundState",
                "refundedCentavos", "refundPendingCentavos", "refundableCentavos", "refundCount",
                // A counter sale adds what the cashier was handed, what they gave back and who took it. All
                // three are null for a payment a provider settled, and none of them names a diner.
                "tenderedCentavos", "changeCentavos", "collectedBy");
        assertThat(map(at(schemas, "StaffPaymentSummary", "properties")).keySet()).containsExactlyInAnyOrder(
                "totalCount", "successfulCount", "collectedCentavos", "pendingCount", "pendingCentavos",
                "failedCount", "refundedCentavos", "netCollectedCentavos");
        assertThat(String.valueOf(at(schemas, "StaffPayment", "properties", "providerSessionId", "description")))
                .contains("masked");
        assertThat(String.valueOf(at(schemas, "StaffPayment", "description"))).contains("masked");
    }

    // ---------------------------------------------------------------------------- the refund contract (§5.3)

    @Test
    void documentsTheTwoAdminOnlyMoneyOperationsWithTheirThreeSuccessCodes() {
        Map<String, Object> cancel = map(at(document, "paths", "/api/staff/v1/orders/{orderId}/cancel", "post"));
        Map<String, Object> refund = map(at(document, "paths", "/api/staff/v1/orders/{orderId}/refunds", "post"));

        assertThat(at(cancel, "operationId")).isEqualTo("cancelStaffOrder");
        assertThat(at(refund, "operationId")).isEqualTo("createOrderRefund");
        for (Map<String, Object> operation : List.of(cancel, refund)) {
            assertThat((List<Object>) at(operation, "security")).as("the staff bearer token")
                    .isEqualTo(List.of(Map.of("StaffBearer", List.of())));
            assertThat(at(operation, "requestBody", "required")).isEqualTo(true);
        }
        // A cancel is 200 when nothing is left open and 202 when the money leg is unfinished.
        assertThat(map(at(cancel, "responses")).keySet()).contains("200", "202", "401", "403", "404", "409", "429");
        // A refund is 200 on a replay, 201 when the provider decided and 202 when no decision has been heard.
        assertThat(map(at(refund, "responses")).keySet())
                .contains("200", "201", "202", "400", "401", "403", "404", "409", "429");
        assertThat(map(at(refund, "responses", "201", "headers")).keySet())
                .as("a refund has no URL of its own, so no Location header points at one")
                .containsExactly("Cache-Control");
    }

    @Test
    void theMoneyFieldsAKitchenCallerNeverReceivesAreAbsentFromEveryRequiredList() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));

        // "Absent" is a missing key rather than a null, which is why these stay out of required (§5.3).
        assertThat((List<Object>) at(schemas, "StaffOrderSummary", "required"))
                .doesNotContain("refundState", "refundedCentavos")
                .contains("cancelledAt");
        assertThat((List<Object>) at(schemas, "StaffOrderDetail", "required"))
                .doesNotContain("refundState", "refundedCentavos", "refundableCentavos", "refundPendingCentavos",
                        "refundsUnavailable", "lastAction", "paymentMethod")
                .contains("cancelledAt", "refunds");
        assertThat(at(schemas, "OrderPaymentMethod", "enum"))
                .as("the rail, at the grain the console acts on, and never the provider's own method name")
                .isEqualTo(List.of("CASH", "PROVIDER"));
        // The four a cook does receive are required, because the ticket cannot be read without them. A staff line
        // is the public one plus its two staff fields, so its own required list names only those two.
        List<?> composed = (List<?>) at(schemas, "StaffOrderItem", "allOf");
        List<Object> staffItem = (List<Object>) at(composed.get(1), "required");
        assertThat(staffItem).contains("orderItemId", "refundableQuantity");
        assertThat((List<Object>) at(schemas, "KitchenOrderItem", "required")).contains("cancelledQuantity");
        assertThat((List<Object>) at(schemas, "PublicOrderItem", "required")).contains("cancelledQuantity");
    }

    @Test
    void theRefundSchemasAreCompleteStrictAndCarryNoProviderPayload() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));

        assertThat(at(schemas, "RefundMode", "enum")).isEqualTo(List.of("FULL", "AMOUNT", "LINES"));
        assertThat(at(schemas, "RefundStatus", "enum"))
                .isEqualTo(List.of("REQUESTED", "PENDING", "SUCCEEDED", "FAILED"));
        assertThat(at(schemas, "RefundState", "enum"))
                .isEqualTo(List.of("NONE", "PENDING", "PARTIALLY_REFUNDED", "FULLY_REFUNDED"));
        assertThat(at(schemas, "RefundsUnavailableReason", "enum"))
                .isEqualTo(List.of("EXTERNAL_REFUND", "NO_PROVIDER_PAYMENT_ID"));
        assertThat(at(schemas, "OrderActionReason", "enum")).isEqualTo(List.of("CUSTOMER_CANCELLED",
                "ITEM_UNAVAILABLE", "WRONG_ORDER", "KITCHEN_ERROR", "DUPLICATE_ORDER", "PRICE_DISPUTE", "OTHER"));
        assertThat(at(schemas, "OrderAction", "enum")).isEqualTo(List.of("CANCEL_UNPAID", "CANCEL_PAID",
                "REFUND_FULL", "REFUND_AMOUNT", "REFUND_LINES"));

        // Every field of a refund is required: a reader never has to guess whether a number was omitted.
        assertThat((List<Object>) at(schemas, "OrderRefund", "required"))
                .containsExactlyInAnyOrderElementsOf(map(at(schemas, "OrderRefund", "properties")).keySet());
        assertThat((List<Object>) at(schemas, "OrderRefundLine", "required"))
                .containsExactlyInAnyOrderElementsOf(map(at(schemas, "OrderRefundLine", "properties")).keySet());
        assertThat(String.valueOf(at(schemas, "OrderRefund", "properties", "providerRefundId", "description")))
                .contains("masked");
        assertThat(map(at(schemas, "OrderRefund", "properties")).keySet()).noneMatch(property -> property
                .toLowerCase().matches(".*(token|hash|secret|credential|payload|signature|restaurantid).*"));

        // The two requests are strict and name exactly what they need.
        assertThat(at(schemas, "CancelOrderRequest", "additionalProperties")).isEqualTo(false);
        assertThat(at(schemas, "CancelOrderRequest", "required"))
                .isEqualTo(List.of("clientRequestId", "expectedVersion", "reasonCode"));
        assertThat(map(at(schemas, "CancelOrderRequest", "properties")).keySet())
                .as("a cancel cannot name an amount, and carries only the manager's grant besides")
                .containsExactlyInAnyOrder("clientRequestId", "expectedVersion", "reasonCode", "note",
                        "managerOverrideToken");
        assertThat(at(schemas, "RefundRequest", "additionalProperties")).isEqualTo(false);
        assertThat(at(schemas, "RefundRequest", "required"))
                .isEqualTo(List.of("clientRequestId", "expectedVersion", "reasonCode", "mode"));
        assertThat(at(schemas, "RefundRequest", "properties", "amountCentavos", "minimum")).isEqualTo(100);
        assertThat(((Number) at(schemas, "RefundRequest", "properties", "amountCentavos", "maximum")).longValue())
                .as("the contract maximum equals the arithmetic guard's default")
                .isEqualTo(2_000_000_000L);
        assertThat(at(schemas, "RefundLineRequest", "additionalProperties")).isEqualTo(false);
        assertThat(at(schemas, "RefundLineRequest", "required")).isEqualTo(List.of("orderItemId", "quantity"));
    }

    @Test
    void theDinersRefundCarriesOnlyTheirOwnMoneyAndNothingOfTheRestaurants() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));

        assertThat(map(at(schemas, "PublicOrderRefund", "properties")).keySet())
                .as("no refundable remainder, no refund count, no staff reason code")
                .doesNotContain("refundableCentavos", "refundCount", "reasonCode", "note", "providerRefundId",
                        "requestedBy", "requestedByName");
        assertThat(map(at(schemas, "PublicOrderRefund", "properties")).keySet())
                .contains("state", "refundedCentavos", "refundPendingCentavos", "claimLink");
    }

    // ------------------------------------------------------------------------------ the receipt contract (§3)

    @Test
    void documentsTheThreeReceiptOperationsWithTheirAccessAndTheirUnpaidRefusal() {
        Object diner = at(document, "paths", "/api/public/v1/orders/{publicId}/receipt", "get");
        Object staff = at(document, "paths", "/api/staff/v1/orders/{orderId}/receipt", "get");
        Object print = at(document, "paths", "/api/staff/v1/orders/{orderId}/receipt/prints", "post");

        assertThat(at(diner, "operationId")).isEqualTo("getOrderReceipt");
        assertThat(at(staff, "operationId")).isEqualTo("getStaffOrderReceipt");
        assertThat(at(print, "operationId")).isEqualTo("recordReceiptPrint");
        // The diner's copy is the order token's own capability, exactly as order status is.
        assertThat(at(diner, "security")).isEqualTo(List.of());
        List<?> dinerParameters = (List<?>) at(document, "paths", "/api/public/v1/orders/{publicId}/receipt",
                "parameters");
        Object token = dinerParameters.stream().filter(p -> "X-Order-Token".equals(at(p, "name"))).findFirst()
                .orElseThrow();
        assertThat(at(token, "in")).isEqualTo("header");
        assertThat(at(token, "required")).isEqualTo(true);
        assertThat(map(at(diner, "responses")).keySet()).containsExactlyInAnyOrder("200", "404", "409", "429");
        // Reading a receipt and reprinting one are the counter's work; the kitchen holds neither permission, so
        // a kitchen caller still has no route to a receipt at all.
        for (Object operation : List.of(staff, print)) {
            assertThat(at(operation, "security")).isEqualTo(List.of(Map.of("StaffBearer", List.of())));
            assertThat(String.valueOf(at(operation, "description")))
                    .contains("(`ADMIN`, `MANAGER`, `CASHIER`)").doesNotContain("`KITCHEN`");
            assertThat(map(at(operation, "responses")).keySet())
                    .contains("400", "401", "403", "404", "409", "429");
            assertThat(at(operation, "tags")).isEqualTo(List.of("Receipts"));
        }
        assertThat(at(diner, "responses", "200", "headers", "Cache-Control", "schema", "const"))
                .isEqualTo("no-store");
        assertThat(at(staff, "responses", "200", "headers", "Cache-Control", "schema", "const"))
                .isEqualTo("no-store");
        assertThat(map(at(print, "responses")).keySet()).contains("201").doesNotContain("200");
        assertThat(map(at(print, "responses", "201", "headers")).keySet())
                .as("a print has no URL of its own, so no Location header points at one")
                .containsExactly("Cache-Control");
        // Receipts are read-only on every path: there is no PUT or DELETE anywhere in the tag.
        assertThat(map(at(document, "paths", "/api/public/v1/orders/{publicId}/receipt")).keySet())
                .containsExactlyInAnyOrder("parameters", "get");
        assertThat(map(at(document, "paths", "/api/staff/v1/orders/{orderId}/receipt")).keySet())
                .containsExactlyInAnyOrder("parameters", "get");
        assertThat(map(at(document, "paths", "/api/staff/v1/orders/{orderId}/receipt/prints")).keySet())
                .containsExactlyInAnyOrder("parameters", "post");
        assertThat(String.valueOf(at(document, "components", "responses", "ReceiptNotAvailable", "description")))
                .contains("receipt-not-available");
        assertThat(String.valueOf(at(document, "tags").toString())).contains("Receipts");
    }

    @Test
    void receiptSchemasAreStrictAndCarryNoTenantIdentityTokenOrDinersName() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));

        for (String name : List.of("Receipt", "ReceiptRestaurant", "ReceiptOrder", "ReceiptPayment",
                "ReceiptAmounts", "ReceiptLine", "ReceiptStatutoryDiscount", "ReceiptPromotion",
                "ReceiptCreditNote", "ReceiptCreditNoteLine", "StaffReceipt", "ReceiptPrint",
                "ReceiptPrintRequest", "TaxSettingsRequest", "PublicTax")) {
            assertThat(at(schemas, name, "additionalProperties")).as(name).isEqualTo(false);
        }
        for (String name : List.of("Receipt", "ReceiptRestaurant", "ReceiptOrder", "ReceiptPayment", "ReceiptLine",
                "ReceiptCreditNote", "StaffReceipt", "ReceiptPrint")) {
            assertThat(map(at(schemas, name, "properties")).keySet()).as(name).noneMatch(property -> property
                    .toLowerCase().matches(".*(key|bucket|secret|credential|hash|token|restaurantid|tenant"
                            + "|publicid|orderid|claimid|paymentid).*"));
        }
        // The staff-only refund note and the provider transfer link are a bearer capability and an internal note:
        // neither reaches a diner, so neither is a property a credit note even has.
        assertThat(map(at(schemas, "ReceiptCreditNote", "properties")).keySet())
                .doesNotContain("note", "claimLink", "providerTransferLink", "providerRefundId");
        // The diner's own copy never carries the claim holder's name; only the staff copy does.
        assertThat(map(at(schemas, "ReceiptStatutoryDiscount", "properties")).keySet())
                .containsExactlyInAnyOrder("type", "status", "maskedIdReference", "idType", "vatExemptCentavos",
                        "discountCentavos")
                .doesNotContain("customerName", "idReference");
        assertThat(map(at(schemas, "Receipt", "properties")).keySet()).doesNotContain("statutoryCustomerName");
        // The staff copy names the receipt row it rendered, which is what a print job points at: a queued
        // document has to say which document it is, and the number alone is not a key. It is the restaurant's own
        // identifier for its own receipt, which is why the rule above still refuses every tenant and public id.
        assertThat(map(at(schemas, "StaffReceipt", "properties")).keySet())
                .containsExactlyInAnyOrder("receiptId", "receipt", "statutoryCustomerName", "prints", "reprint");
        // Every amount of the block is required: a reader never has to guess whether a number was omitted.
        assertThat((List<Object>) at(schemas, "ReceiptAmounts", "required"))
                .containsExactlyInAnyOrderElementsOf(map(at(schemas, "ReceiptAmounts", "properties")).keySet());
        assertThat(at(schemas, "Receipt", "properties", "currency", "const")).isEqualTo("PHP");
        String receiptNumber = String.valueOf(at(schemas, "Receipt", "properties", "receiptNumber", "pattern"));
        // A restaurant that has entered no series still prints ten bare digits; one that has entered a permit
        // prefix prints the prefix in front of them. Both are the same number the receipt was issued with.
        assertThat(List.of("0000000001", "OR-0000000001", "SI0000000001")).allMatch(text -> text.matches(
                receiptNumber));
        assertThat(List.of("1", "000000000A", "or-0000000001", "TOOLONGPREFIX0000000001"))
                .noneMatch(text -> text.matches(receiptNumber));
        assertThat("0000000001-CN2").matches(String.valueOf(at(schemas, "ReceiptCreditNote", "properties",
                "creditNoteNumber", "pattern")));
        assertThat(at(schemas, "VatRegistration", "enum")).isEqualTo(List.of("VAT_REGISTERED", "NON_VAT"));
        // A reason is the existing enum rather than free text, so a credit note can never print a staff sentence.
        assertThat(at(schemas, "ReceiptCreditNote", "properties", "reasonCode", "$ref"))
                .isEqualTo("#/components/schemas/OrderActionReason");
    }

    @Test
    void theTaxSettingsAcceptEveryWrittenTinFormAndStateWhatClearsAField() {
        Map<String, Object> schemas = map(at(document, "components", "schemas"));

        String tin = String.valueOf(at(schemas, "TaxSettingsRequest", "properties", "tin", "pattern"));
        assertThat(List.of("123456789", "123-456-789", "123 456 789", "123-456-789-000", "123456789000"))
                .allMatch(text -> text.matches(tin));
        // 13 and 14 digits are refused too: the pattern states exactly what TaxSettings.normalizedTin accepts,
        // so a TIN the browser lets through is never one the server then answers 400 for.
        assertThat(List.of("12345678", "123-456-78", "abc-456-789", "1234567890000", "12345678900000",
                "123456789000000")).noneMatch(text -> text.matches(tin));
        assertThat(at(schemas, "TaxSettingsRequest", "required"))
                .isEqualTo(List.of("vatRegistration", "registeredName"));
        assertThat(at(schemas, "TaxSettingsRequest", "properties", "registeredName", "maxLength")).isEqualTo(200);
        assertThat(String.valueOf(at(schemas, "TaxSettingsRequest", "properties", "branchCode", "pattern")))
                .isEqualTo("^[0-9]{3,5}$");
        // A whole-document replace needs an explicit null to clear a field, which is why these are nullable.
        for (String nullable : List.of("tin", "businessAddress", "branchCode", "birPermit", "invoiceSeries")) {
            assertThat((List<Object>) at(schemas, "TaxSettingsRequest", "properties", nullable, "type"))
                    .as(nullable).contains("null");
        }
        // The nine BIR fields of phase 3 sit beside the original seven: the permit's own number and dates, the
        // machine identification and serial, the accreditation, and the series a receipt number is built from.
        assertThat(map(at(schemas, "TaxSettings", "properties")).keySet())
                .containsExactlyInAnyOrder("vatRegistration", "registeredName", "tin", "businessAddress",
                        "branchCode", "birPermit", "invoiceSeries", "official",
                        "birPermitNumber", "birPermitIssuedOn", "birPermitValidUntil", "birMin",
                        "birSerialNumber", "birAccreditationNumber", "invoiceSeriesPrefix", "invoiceSeriesStart",
                        "invoiceSeriesEnd", "invoiceSeriesLocked", "invoiceSeriesExhausted")
                .noneMatch(property -> property.toLowerCase()
                        .matches(".*(key|bucket|secret|credential|hash|token|restaurantid|tenant).*"));
        assertThat(String.valueOf(at(document, "paths", "/api/staff/v1/settings", "put", "description")))
                .contains("tax-settings-invalid");
    }
    @Test
    void documentsTheReportsOperationsForAdminsOnlyWithBoundedRangesAndNoPersonalData() {
        Map<String, String> operations = Map.of(
                "/api/staff/v1/reports/sales", "getSalesReport",
                "/api/staff/v1/reports/sales/export.csv", "exportSalesReport",
                "/api/staff/v1/reports/breakdown", "getSalesBreakdown",
                "/api/staff/v1/reports/breakdown/export.csv", "exportSalesBreakdown",
                "/api/staff/v1/reports/payments", "getPaymentReport",
                "/api/staff/v1/reports/payments/export.csv", "exportPaymentReport",
                "/api/staff/v1/reports/statutory-discounts", "getStatutoryReport",
                "/api/staff/v1/reports/statutory-discounts/export.csv", "exportStatutoryReport");
        operations.forEach((route, operationId) -> {
            Object operation = at(document, "paths", route, "get");
            assertThat(operation).as(route).isNotNull();
            assertThat(at(operation, "operationId")).as(route).isEqualTo(operationId);
            assertThat(at(operation, "security")).as(route).isEqualTo(List.of(Map.of("StaffBearer", List.of())));
            assertThat(map(at(operation, "responses")).keySet()).as(route).contains("400", "401", "403", "429");
            assertThat(String.valueOf(at(operation, "description"))).as(route).contains("ADMIN");
            // Both dates are required on every report, so an unbounded aggregate cannot be asked for by omission.
            assertThat(String.valueOf(at(operation, "parameters"))).as(route)
                    .contains("ReportFrom").contains("ReportTo");
        });
        for (String export : List.of("/api/staff/v1/reports/sales/export.csv",
                "/api/staff/v1/reports/breakdown/export.csv", "/api/staff/v1/reports/payments/export.csv",
                "/api/staff/v1/reports/statutory-discounts/export.csv")) {
            assertThat(map(at(document, "paths", export, "get", "responses")).keySet()).as(export).contains("409");
            assertThat(String.valueOf(at(document, "paths", export, "get", "responses", "200")))
                    .as(export).contains("ReportCsv");
        }
        assertThat(at(document, "components", "parameters", "ReportFrom", "required")).isEqualTo(true);
        assertThat(at(document, "components", "parameters", "ReportTo", "required")).isEqualTo(true);
        assertThat(String.valueOf(at(document, "components", "parameters", "ReportTo", "description")))
                .contains("366 days");
        assertThat(map(at(document, "components", "responses", "ReportCsv", "content")).keySet())
                .containsExactly("text/csv");
        Map<String, Object> schemas = map(at(document, "components", "schemas"));
        for (String name : List.of("ReportRange", "SalesTotals", "SalesDay", "SalesReport", "SalesBreakdownRow",
                "SalesBreakdownPage", "PaymentStatusRow", "PaymentMethodRow", "RefundStatusRow", "PaymentReport",
                "StatutoryClaimRow", "StatutoryTotals", "StatutoryDay", "StatutoryReport")) {
            assertThat(at(schemas, name, "additionalProperties")).as(name).isEqualTo(false);
            assertThat(map(at(schemas, name, "properties")).keySet()).as(name).noneMatch(property -> property
                    .toLowerCase().matches(".*(key|bucket|secret|credential|hash|token|restaurantid|tenant"
                            + "|publicid|orderid|claimid|paymentid|customername|idreference|email).*"));
        }
        // A report is a set of totals: no claim row, day row or export ever names or part-names a person.
        assertThat(map(at(schemas, "StatutoryClaimRow", "properties")).keySet())
                .containsExactlyInAnyOrder("claimType", "status", "claimCount", "discountCentavos",
                        "vatExemptCentavos");
        assertThat(at(schemas, "SalesReport", "properties", "serviceChargeSupported", "const")).isEqualTo(true);
        assertThat(at(schemas, "PaymentReport", "properties", "providerFeesAvailable", "const")).isEqualTo(false);
        assertThat(at(schemas, "PaymentReport", "properties", "payoutDataAvailable", "const")).isEqualTo(false);
        assertThat(at(schemas, "ReportRange", "properties", "timeZone", "const")).isEqualTo("Asia/Manila");
        assertThat(at(schemas, "ReportRange", "properties", "days", "maximum")).isEqualTo(366);
        assertThat(at(schemas, "SalesDimension", "enum"))
                .isEqualTo(List.of("ITEM", "CATEGORY", "HOUR", "TABLE", "CHAIR", "PAYMENT_METHOD"));
        assertThat((List<Object>) at(schemas, "SalesTotals", "required"))
                .containsExactlyInAnyOrderElementsOf(map(at(schemas, "SalesTotals", "properties")).keySet());
        assertThat(at(schemas, "SalesReport", "properties", "currency", "const")).isEqualTo("PHP");
    }
}