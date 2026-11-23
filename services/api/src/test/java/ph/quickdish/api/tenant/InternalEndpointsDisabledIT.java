package ph.quickdish.api.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.OperatorKeyFilter;

/** Without QUICKDISH_OPERATOR_KEY the internal API must not exist, even for a client that sends a key. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "quickdish.operator.key=")
@ActiveProfiles("test")
@Testcontainers
class InternalEndpointsDisabledIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private ApplicationContext context;
    @LocalServerPort
    private int port;

    @Test
    void controllerAndFilterAreNotRegistered() {
        assertThat(context.getBeanNamesForType(InternalRestaurantController.class)).isEmpty();
        assertThat(context.getBeanNamesForType(OperatorKeyFilter.class)).isEmpty();
    }

    @Test
    void internalRoutesAnswerNotFoundEvenWithAKey() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        for (HttpRequest request : new HttpRequest[] {
                HttpRequest.newBuilder(uri("/api/internal/v1/restaurants"))
                        .header("X-Operator-Key", "anything-at-all").header("Idempotency-Key", "disabled-key-1")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                HttpRequest.newBuilder(uri("/api/internal/v1/restaurants/%s/paymongo-credentials"
                                .formatted(UUID.randomUUID())))
                        .header("X-Operator-Key", "anything-at-all").header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString("{}")).build()}) {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(404);
        }
    }

    private URI uri(String path) {
        return URI.create("http://localhost:%d%s".formatted(port, path));
    }
}
