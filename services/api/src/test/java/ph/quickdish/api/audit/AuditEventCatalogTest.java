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
 */
class AuditEventCatalogTest {

    private static final Path MIGRATION = Path.of("src", "main", "resources", "db", "migration",
            "V34__staff_roles_and_audit.sql");

    private static String migration;

    @BeforeAll
    static void readTheMigration() throws IOException {
        migration = Files.readString(MIGRATION, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    void theDatabaseAcceptsExactlyTheEventsTheEnumDeclares() {
        assertThat(quotedNamesIn("audit_events_event_valid"))
                .containsExactlyInAnyOrderElementsOf(names(AuditEvent.values()));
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
     * declaration is the last mention of the name, because a widened check is dropped before it is re-added, and
     * the body runs to whichever comes first: the end of the statement, or the next constraint of the same table.
     */
    private static Set<String> quotedNamesIn(String constraintName) {
        int start = migration.lastIndexOf("constraint " + constraintName);
        assertThat(start).as(constraintName + " is declared in " + MIGRATION).isNotNegative();
        int end = Math.min(endAt(migration.indexOf(";", start)), endAt(migration.indexOf("),\n", start)));
        String body = migration.substring(start, end);
        Matcher matcher = Pattern.compile("'([A-Z_]+)'").matcher(body);
        Set<String> names = new java.util.LinkedHashSet<>();
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    private static int endAt(int index) {
        return index < 0 ? migration.length() : index;
    }

    private static Set<String> names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).collect(Collectors.toCollection(java.util.LinkedHashSet::new));
    }
}
