package ph.quickdish.api.offline;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * The two lists offline operation is defined by: the acts a terminal may queue, and the reasons the server gives
 * for refusing one. Both are a CHECK on the column as well as an enum, and a value in one and not the other is a
 * row the application can build and the database will reject — at a counter whose network has just come back,
 * which is the worst moment to discover it.
 */
class OfflineCatalogTest {

    private static String migration() throws IOException {
        try (var stream = new ClassPathResource("db/migration/V44__offline_commands.sql").getInputStream()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void everyConflictCodeIsOneTheColumnAccepts() throws IOException {
        String sql = migration();

        for (OfflineConflictCode code : OfflineConflictCode.values()) {
            assertThat(sql).as("%s has no place in the conflict CHECK", code).contains("'" + code.name() + "'");
        }
    }

    @Test
    void everyQueueableActIsOneTheColumnAccepts() throws IOException {
        String sql = migration();

        for (OfflineCommandKind kind : OfflineCommandKind.values()) {
            assertThat(sql).as("%s has no place in the kind CHECK", kind).contains("'" + kind.name() + "'");
        }
    }

    @Test
    void nothingButCashIsRepresentableOffline() {
        // The rule the whole feature rests on: no provider request can be queued, because QuickDish recording a
        // payment itself is a payment nothing has confirmed. A new kind here is a product decision, not an
        // addition, which is why the list is written out rather than derived.
        assertThat(Stream.of(OfflineCommandKind.values()).map(Enum::name))
                .containsExactlyInAnyOrder("COLLECT_ORDER_CASH", "COLLECT_SHARE_CASH", "RECORD_DRAWER_MOVEMENT",
                        "HOLD_CART");
    }

    @Test
    void aQueuedActIsTheOnlyOneThatHoldsTheDayOpen() {
        // A close and a Z-read are refused while any act of that register is still queued, so these three states
        // are what "everything this terminal took has been written down" is decided by.
        assertThat(Stream.of(OfflineCommandState.values()).map(Enum::name))
                .containsExactly("QUEUED", "APPLIED", "REJECTED");
    }

    @Test
    void aConflictCodeCoversEveryReasonTheProductRefusesAnOfflineAct() {
        // Each of these is a conflict the audit report named as one offline cash operation has to handle, so the
        // list standing still is the point: a reason with no code would surface to a cashier as prose.
        List<String> codes = Arrays.stream(OfflineConflictCode.values()).map(Enum::name).toList();

        assertThat(codes).contains("STOCK_UNAVAILABLE", "PROMOTION_LAPSED", "CLAIM_NEEDS_VERIFICATION",
                "RECEIPT_ALREADY_ISSUED", "SHIFT_CLOSED_ELSEWHERE", "SUBJECT_ALREADY_SETTLED",
                "SNAPSHOT_UNKNOWN", "SNAPSHOT_RETIRED");
    }
}
