package ph.quickdish.api.tab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The acts a tab's own trail accepts, in Java and in the database, are one list. {@code V33__table_tab.sql}
 * declares it and {@code V40__cashier_assisted_tabs.sql} widens it for the three acts that serve a table from
 * the counter; an act added to {@link TabStaffAction.Action} without the migration would be refused at insert
 * time, in production, by a check constraint.
 *
 * <p>The second constraint is the pairing rule: exactly the acts about one share carry a {@code share_id}.
 * Opening a tab, adding a round and preparing a split are all about the whole bill, so widening the first list
 * must not widen that one — which is the mistake this file exists to catch.
 */
class TabStaffActionCatalogTest {

    private static final List<Path> MIGRATIONS = List.of(
            Path.of("src", "main", "resources", "db", "migration", "V33__table_tab.sql"),
            Path.of("src", "main", "resources", "db", "migration", "V40__cashier_assisted_tabs.sql"));

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());

    private static String migrations;

    @BeforeAll
    static void readTheMigrations() throws IOException {
        StringBuilder text = new StringBuilder();
        for (Path path : MIGRATIONS) {
            text.append(Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n")).append('\n');
        }
        migrations = text.toString();
    }

    @Test
    void theDatabaseAcceptsExactlyTheActsTheEnumDeclares() {
        List<String> declared = Arrays.stream(TabStaffAction.Action.values()).map(Enum::name).toList();

        assertThat(quotedNamesIn("tab_staff_actions_action_valid"))
                .containsExactlyInAnyOrderElementsOf(declared);
        assertThat(declared).contains("OPEN_TAB", "ADD_ROUND", "CREATE_SPLIT");
    }

    @Test
    void onlyTheTwoActsAboutOneShareNameOne() {
        assertThat(quotedNamesIn("tab_staff_actions_share_consistent"))
                .as("serving a table is about the whole bill, so none of the three new acts names a share")
                .containsExactlyInAnyOrder("VOID_SHARE", "REFUND_SHARE");
        for (TabStaffAction.Action action : TabStaffAction.Action.values()) {
            assertThat(action.namesAShare()).as(action.name())
                    .isEqualTo(action == TabStaffAction.Action.VOID_SHARE
                            || action == TabStaffAction.Action.REFUND_SHARE);
        }
    }

    @Test
    void recordingAnActAboutTheWholeBillWithAShareIsRefusedBeforeItIsWritten() {
        UUID tabId = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        Instant now = Instant.parse("2026-03-23T12:00:00Z");

        for (TabStaffAction.Action action : List.of(TabStaffAction.Action.OPEN_TAB,
                TabStaffAction.Action.ADD_ROUND, TabStaffAction.Action.CREATE_SPLIT)) {
            assertThat(TabStaffAction.record(TENANT, tabId, null, action, null, null, actor, null,
                    UUID.randomUUID(), now).getShareId()).as(action.name()).isNull();
            assertThatThrownBy(() -> TabStaffAction.record(TENANT, tabId, UUID.randomUUID(), action, null, null,
                    actor, null, UUID.randomUUID(), now))
                    .as(action.name())
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    /** The quoted names inside the body of the last declaration of one named check constraint. */
    private static Set<String> quotedNamesIn(String constraintName) {
        int start = migrations.lastIndexOf("constraint " + constraintName + " check");
        assertThat(start).as(constraintName + " is declared in one of " + MIGRATIONS).isNotNegative();
        int statementEnd = migrations.indexOf(";", start);
        int nextConstraint = migrations.indexOf("),\n", start);
        int end = Math.min(endAt(statementEnd), endAt(nextConstraint));
        Matcher matcher = Pattern.compile("'([A-Z_]+)'").matcher(migrations.substring(start, end));
        Set<String> names = new LinkedHashSet<>();
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    private static int endAt(int index) {
        return index < 0 ? migrations.length() : index;
    }
}
