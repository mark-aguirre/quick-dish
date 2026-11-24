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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * Guards the checked-in OpenAPI baseline: it is OpenAPI 3.1, every reference resolves, the Task 3
 * operations are present, and no response schema can carry a secret.
 */
class OpenApiContractTest {

    private static final Path CONTRACT = Path.of("..", "..", "contracts", "openapi", "quickdish.yaml");
    private static final Pattern REF = Pattern.compile("^\\s*\\$ref:\\s*'#/([^']+)'\\s*$");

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
}
