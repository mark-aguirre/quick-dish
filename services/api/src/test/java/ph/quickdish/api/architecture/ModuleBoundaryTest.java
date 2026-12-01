package ph.quickdish.api.architecture;

import static com.tngtech.archunit.lang.SimpleConditionEvent.violated;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import jakarta.persistence.Entity;
import java.util.List;
import java.util.Optional;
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
            "promotion");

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
