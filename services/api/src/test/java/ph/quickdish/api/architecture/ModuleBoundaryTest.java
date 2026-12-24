package ph.quickdish.api.architecture;

import static com.tngtech.archunit.lang.SimpleConditionEvent.violated;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import jakarta.persistence.Entity;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.PagingAndSortingRepository;
import org.springframework.data.repository.Repository;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * Enforces the modular-monolith boundaries and the fail-closed tenant conventions.
 * Feature packages expose application services and DTOs only; JPA entities and
 * repositories stay private to the feature that owns them.
 */
@AnalyzeClasses(packages = "ph.quickdish.api", importOptions = ImportOption.DoNotIncludeTests.class)
class ModuleBoundaryTest {

    private static final String ROOT = "ph.quickdish.api.";
    private static final List<String> FEATURES = List.of(
            "tenant", "identity", "catalog", "diningtable", "ordering", "payment", "kitchen", "discount",
            "promotion", "receipt", "reports", "tab", "shift", "privacy", "printing", "offline");

    @ArchTest
    static final ArchRule featuresDoNotUseEachOthersEntitiesOrRepositories =
            classes().should(notDependOnAnotherFeaturesPersistenceTypes())
                    .because("a feature may only use another feature through its application services and DTOs");

    @ArchTest
    static final ArchRule entitiesAndRepositoriesLiveInsideAFeaturePackage =
            classes().that().areAnnotatedWith(Entity.class)
                    .or().areAssignableTo(Repository.class)
                    .should().resideInAnyPackage(
                            FEATURES.stream().map(feature -> ROOT + feature + "..").toArray(String[]::new))
                    .because("the boundary rule only protects types owned by a known feature");

    @ArchTest
    static final ArchRule repositoriesDoNotInheritUnscopedCrudMethods =
            noClasses().that().areAssignableTo(Repository.class)
                    .should().beAssignableTo(CrudRepository.class)
                    .orShould().beAssignableTo(PagingAndSortingRepository.class)
                    .because("inherited findById/findAll/deleteById bypass the restaurant_id filter");

    @ArchTest
    static final ArchRule controllersNeverTouchEntities =
            noClasses().that().haveSimpleNameEndingWith("Controller")
                    .should().dependOnClassesThat().areAnnotatedWith(Entity.class)
                    .because("controllers speak in request/response DTOs; entities never reach the wire");

    @ArchTest
    static final ArchRule tenantOwnedEntitiesImplementTenantScoped =
            classes().that().areAnnotatedWith(Entity.class)
                    .and().doNotHaveFullyQualifiedName("ph.quickdish.api.tenant.Restaurant")
                    .should().implement(TenantScoped.class);

    @ArchTest
    static final ArchRule repositoryQueriesAreExplicitlyTenantScoped =
            methods().that().areDeclaredInClassesThat().areAssignableTo(Repository.class)
                    .and().areDeclaredInClassesThat().doNotHaveSimpleName("RestaurantRepository")
                    .and().doNotHaveName("save")
                    .and().doNotHaveName("saveAndFlush")
                    .should().haveNameMatching(".*(RestaurantId|InCurrentTenant).*")
                    .because("every tenant-owned repository query is scoped by restaurant_id");

    @ArchTest
    static final ArchRule paymentReachesTheActionTrailOnlyThroughOrderAmendment =
            noClasses().that().resideInAPackage(ROOT + "payment..")
                    .should().dependOnClassesThat().haveFullyQualifiedName(ROOT + "ordering.OrderStaffAction")
                    .orShould().dependOnClassesThat()
                    .haveFullyQualifiedName(ROOT + "ordering.OrderStaffActionRepository")
                    .because("RefundService and PaymentExpiryService reach the action trail only through "
                            + "OrderAmendment.recordAction and actionCounts");

    /**
     * The one assertion §6.11 needs that a type-level rule cannot give: {@code ModuleBoundaryTest} catches a class
     * that <em>imports</em> another feature's entity, but hand-written SQL naming another feature's table is just
     * a string. The refund tables belong to {@code payment}, {@code kitchen_stations} belongs to {@code kitchen}
     * and {@code categories} belongs to {@code catalog}. So the source of {@code ordering} is read.
     */
    @Test
    void noClassInOrderingNamesAnotherFeaturesTablesInSql() throws IOException {
        Path ordering = Path.of("src/main/java/ph/quickdish/api/ordering");
        assertThat(ordering).as("the ordering feature's source").isDirectory();

        try (Stream<Path> sources = Files.walk(ordering)) {
            List<String> offenders = sources
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .filter(path -> namesAnotherFeaturesTable(read(path)))
                    .map(path -> path.getFileName().toString())
                    .toList();

            assertThat(offenders)
                    .as("payment owns order_refunds and order_refund_lines, kitchen owns kitchen_stations and "
                            + "catalog owns categories; ordering reads them through OrderRefundQuery, "
                            + "RefundLineQuery and StationQuery")
                    .isEmpty();
        }
    }

    /**
     * The four tab tables belong to {@code tab} as well: {@code ordering} places a round and moves one, and it
     * does both through its own {@code orders} rows, never by reading a tab, a split, a share or an allocation.
     */
    @Test
    void noClassInOrderingNamesTheTabTablesInSql() throws IOException {
        Path ordering = Path.of("src/main/java/ph/quickdish/api/ordering");
        assertThat(ordering).as("the ordering feature's source").isDirectory();

        try (Stream<Path> sources = Files.walk(ordering)) {
            List<String> offenders = sources
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .filter(path -> namesATabTable(read(path)))
                    .map(path -> path.getFileName().toString())
                    .toList();

            assertThat(offenders)
                    .as("tab owns tabs, tab_splits, tab_shares, tab_share_items and tab_staff_actions; ordering "
                            + "knows only that an order may carry a tab id")
                    .isEmpty();
        }
    }

    private static boolean namesATabTable(String source) {
        return source.contains("tab_splits") || source.contains("tab_shares")
                || source.contains("tab_share_items") || source.contains("tab_staff_actions")
                || source.contains("from tabs") || source.contains("join tabs");
    }

    private static boolean namesAnotherFeaturesTable(String source) {
        return source.contains("order_refund_lines") || source.contains("order_refunds")
                || source.contains("kitchen_stations") || source.contains("categories");
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static ArchCondition<JavaClass> notDependOnAnotherFeaturesPersistenceTypes() {
        return new ArchCondition<>("not depend on entities or repositories owned by another feature") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                Optional<String> originFeature = featureOf(origin);
                for (Dependency dependency : origin.getDirectDependenciesFromSelf()) {
                    JavaClass target = dependency.getTargetClass();
                    Optional<String> targetFeature = featureOf(target);
                    boolean persistenceType = target.isAnnotatedWith(Entity.class)
                            || target.isAssignableTo(Repository.class);
                    if (persistenceType && targetFeature.isPresent() && !targetFeature.equals(originFeature)) {
                        events.add(violated(dependency, dependency.getDescription()));
                    }
                }
            }
        };
    }

    private static Optional<String> featureOf(JavaClass javaClass) {
        String packageName = javaClass.getPackageName() + ".";
        return FEATURES.stream().filter(feature -> packageName.startsWith(ROOT + feature + ".")).findFirst();
    }
}
