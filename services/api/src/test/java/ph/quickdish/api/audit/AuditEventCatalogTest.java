package ph.quickdish.api.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.identity.StaffPermissions;
import ph.quickdish.api.identity.StaffRole;

/**
 * The catalog in Java and the catalog in the database are one list, and nothing keeps them one but this test.
 * {@code V34__staff_roles_and_audit.sql} deliberately spells out every event name of all four phases so no later
 * phase has to alter the check constraint; the cost of that choice is that a name added to {@link AuditEvent}
 * without the migration would be refused at insert time, in production, by a constraint. So the enum, the category
 * list, the role list and the overridable-permission list are each compared with the text of the migration that
 * enforces them.
 *
 * <p>A later migration may widen one of those lists, which it does by dropping the check and re-adding it over
 * the whole catalog again. The files are therefore read in order and searched from the end, so the list this
 * test compares against is always the one the database is actually left holding.
 */
class AuditEventCatalogTest {

    /**
     * Every migration that declares or re-declares one of these lists, oldest first: {@code V34} declares them
     * all, {@code V39} widened the three role lists for {@code DEMO}, {@code V40} widened the event catalog for
     * the three acts counter staff take on a tab, and {@code V45} widened it again for the seventeen acts of the
     * cashier program.
     */
    private static final List<Path> MIGRATIONS = List.of(
            Path.of("src", "main", "resources", "db", "migration", "V34__staff_roles_and_audit.sql"),
            Path.of("src", "main", "resources", "db", "migration", "V39__demo_role.sql"),
            Path.of("src", "main", "resources", "db", "migration", "V40__cashier_assisted_tabs.sql"),
            Path.of("src", "main", "resources", "db", "migration", "V45__cashier_program_audit_events.sql"));

    private static String migration;

    @BeforeAll
    static void readTheMigrations() throws IOException {
        StringBuilder text = new StringBuilder();
        for (Path path : MIGRATIONS) {
            text.append(Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n")).append('\n');
        }
        migration = text.toString();
    }

    @Test
    void theDatabaseAcceptsExactlyTheEventsTheEnumDeclares() {
        assertThat(quotedNamesIn("audit_events_event_valid"))
                .containsExactlyInAnyOrderElementsOf(names(AuditEvent.values()));
    }

    @Test
    void theThreeActsOfCounterStaffOnATabAreMoneyEventsTheDatabaseAccepts() {
        List<AuditEvent> acts = List.of(AuditEvent.TAB_OPENED_BY_STAFF, AuditEvent.TAB_ROUND_ADDED_BY_STAFF,
                AuditEvent.TAB_SPLIT_PREPARED_BY_STAFF);

        assertThat(quotedNamesIn("audit_events_event_valid"))
                .containsAll(acts.stream().map(Enum::name).toList());
        assertThat(acts).allSatisfy(event -> {
            assertThat(event.category()).as(event.name()).isEqualTo(AuditCategory.MONEY);
            assertThat(event.subjectType().name()).as(event.name()).isEqualTo("TAB");
        });
        assertThat(AuditEvent.TAB_OPENED_BY_STAFF.detailKeys()).containsExactly("tableLabel");
        assertThat(AuditEvent.TAB_ROUND_ADDED_BY_STAFF.detailKeys())
                .containsExactlyInAnyOrder("roundSequence", "lineCount", "netCentavos");
        assertThat(AuditEvent.TAB_SPLIT_PREPARED_BY_STAFF.detailKeys())
                .containsExactlyInAnyOrder("mode", "shareCount", "amountDueCentavos");
    }

    @Test
    void theDatabaseAcceptsExactlyTheCategoriesTheEnumDeclares() {
        assertThat(quotedNamesIn("audit_events_category_valid"))
                .containsExactlyInAnyOrderElementsOf(names(AuditCategory.values()));
    }

    @Test
    void theDatabaseAcceptsExactlyTheRolesTheMatrixKnows() {
        assertThat(quotedNamesIn("audit_events_actor_roles_valid"))
                .containsExactlyInAnyOrderElementsOf(names(StaffRole.values()));
        assertThat(quotedNamesIn("staff_users_roles_valid"))
                .containsExactlyInAnyOrderElementsOf(names(StaffRole.values()));
        assertThat(quotedNamesIn("staff_change_events_roles_valid"))
                .containsExactlyInAnyOrderElementsOf(names(StaffRole.values()));
    }

    @Test
    void aGrantMayOnlyNameAnOverridablePermission() {
        Set<String> overridable = StaffPermissions.OVERRIDABLE.stream()
                .map(Enum::name)
                .collect(Collectors.toUnmodifiableSet());

        assertThat(quotedNamesIn("staff_override_grants_permission_valid"))
                .as("a grant for a permission no role can reach by override would be unspendable")
                .containsExactlyInAnyOrderElementsOf(overridable);
    }

    @Test
    void everyEventFilesItselfUnderACategoryAndASubject() {
        assertThat(AuditEvent.values()).allSatisfy(event -> {
            assertThat(event.category()).as(event.name()).isNotNull();
            assertThat(event.subjectType()).as(event.name()).isNotNull();
        });
        assertThat(AuditEvent.parse("MENU_PRICE_CHANGED")).contains(AuditEvent.MENU_PRICE_CHANGED);
        assertThat(AuditEvent.parse("menu_price_changed")).isEmpty();
        assertThat(AuditEvent.parse("NOT_AN_EVENT")).isEmpty();
    }

    @Test
    void noEventDeclaresAKeyThatCouldHoldAPersonOrASecret() {
        List<String> suspect = Arrays.stream(AuditEvent.values())
                .flatMap(event -> event.detailKeys().stream())
                .filter(key -> key.toLowerCase().matches(
                        ".*(name|email|phone|address|token|password|secret|credential|idreference|evidence).*"))
                // A table label, a set of field names and a retention period in days are facts about the
                // restaurant's own configuration, not about a person.
                .filter(key -> !List.of("fromTableLabel", "toTableLabel", "changedFields", "changedSections",
                        "claimEvidenceDays").contains(key))
                .toList();

        assertThat(suspect).as("the allow-list is the only thing standing between this column and personal data")
                .isEmpty();
    }

    /**
     * The quoted names inside one named constraint's body, which is how every list in the file is written. The
     * declaration is the last mention of the name that carries the check itself, because a widened check is
     * dropped and validated by name as well, and the body runs to whichever comes first: the end of the
     * statement, or the next constraint of the same table.
     */
    private static Set<String> quotedNamesIn(String constraintName) {
        int start = migration.lastIndexOf("constraint " + constraintName + " check");
        assertThat(start).as(constraintName + " is declared in one of " + MIGRATIONS).isNotNegative();
        int end = Math.min(endAt(migration.indexOf(";", start)), endAt(migration.indexOf("),\n", start)));
        Set<String> names = new java.util.LinkedHashSet<>();
        for (String list : listsIn(migration.substring(start, end))) {
            Matcher matcher = Pattern.compile("'([A-Z_]+)'").matcher(list);
            while (matcher.find()) {
                names.add(matcher.group(1));
            }
        }
        return names;
    }

    /**
     * The parts of a check's body that actually enumerate the permitted names. A list is written either as
     * {@code column in ('A', 'B')} or as {@code column <@ array['A', 'B']::text[]}, and a body may hold more than
     * one of the second kind. Everything outside such a list is excluded, because a check may compare another
     * column against a constant as well — {@code audit_events_actor_roles_valid} also says
     * {@code source = 'SYSTEM'}, which is a source and not a role anybody holds.
     */
    private static List<String> listsIn(String body) {
        List<String> lists = new java.util.ArrayList<>();
        Matcher matcher = Pattern.compile("array\\[([^]]*)]").matcher(body);
        while (matcher.find()) {
            lists.add(matcher.group(1));
        }
        if (lists.isEmpty()) {
            lists.add(body);
        }
        return lists;
    }

    private static int endAt(int index) {
        return index < 0 ? migration.length() : index;
    }

    private static Set<String> names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).collect(Collectors.toCollection(java.util.LinkedHashSet::new));
    }
}
