package ph.quickdish.api.payment.testing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.diningtable.ChairService;
import ph.quickdish.api.diningtable.TableService;

/** Returns generated fixture-only values to an authenticated admin with the E2E server key. */
@RestController
@RequestMapping("/api/test/v1/fixtures")
@Profile("local-e2e & !prod & !production")
public final class TestFixtureController {
    private final TableService tables;
    private final ChairService chairs;
    private final byte[] expectedSecret;

    public TestFixtureController(TableService tables, ChairService chairs,
            @Value("${quickdish.e2e.server-secret:}") String serverSecret) {
        this.tables = tables;
        this.chairs = chairs;
        this.expectedSecret = serverSecret.getBytes(StandardCharsets.UTF_8);
    }

    @GetMapping("/tables/{tableId}/scene")
    Map<String, String> scene(@PathVariable UUID tableId, @RequestHeader("X-E2E-Secret") String secret) {
        requireSecret(secret);
        return Map.of("scene", tables.sceneForLocalE2e(tableId));
    }

    @GetMapping("/tables/{tableId}/chairs/{chairId}/scene")
    Map<String, String> chairScene(@PathVariable UUID tableId, @PathVariable UUID chairId,
            @RequestHeader("X-E2E-Secret") String secret) {
        requireSecret(secret);
        return Map.of("scene", chairs.sceneForLocalE2e(tableId, chairId));
    }

    private void requireSecret(String secret) {
        byte[] supplied = secret.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expectedSecret, supplied)) {
            throw new AccessDeniedException("Invalid E2E server secret");
        }
    }
}
