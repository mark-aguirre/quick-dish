package ph.quickdish.api.common.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class TenantContextTest {

    private final TenantId tenantA = new TenantId(UUID.randomUUID());
    private final TenantId tenantB = new TenantId(UUID.randomUUID());

    @Test
    void requireTenantIdFailsWhenNoTenantIsBound() {
        assertThatThrownBy(TenantContext::requireTenantId)
                .isInstanceOf(TenantContext.MissingTenantException.class);
    }

    @Test
    void runAsBindsTheTenantOnlyForTheSupplier() {
        TenantId seen = TenantContext.runAs(tenantA, TenantContext::requireTenantId);

        assertThat(seen).isEqualTo(tenantA);
        assertThatThrownBy(TenantContext::requireTenantId)
                .isInstanceOf(TenantContext.MissingTenantException.class);
    }

    @Test
    void nestedRunAsRestoresThePreviousTenant() {
        TenantId afterInner = TenantContext.runAs(tenantA, () -> {
            TenantContext.runAs(tenantB, () -> assertThat(TenantContext.requireTenantId()).isEqualTo(tenantB));
            return TenantContext.requireTenantId();
        });

        assertThat(afterInner).isEqualTo(tenantA);
    }

    @Test
    void tenantIsClearedWhenTheSupplierThrows() {
        assertThatThrownBy(() -> TenantContext.runAs(tenantA, () -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(TenantContext::requireTenantId)
                .isInstanceOf(TenantContext.MissingTenantException.class);
    }

    @Test
    void tenantIsNotVisibleOnAnotherThread() throws Exception {
        TenantContext.runAs(tenantA, () -> {
            try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                assertThatThrownBy(() -> executor.submit(TenantContext::requireTenantId).get())
                        .hasCauseInstanceOf(TenantContext.MissingTenantException.class);
            }
            return null;
        });
    }

    @Test
    void rejectsNullTenantArguments() {
        assertThatThrownBy(() -> new TenantId(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> TenantContext.runAs(null, () -> "x")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> TenantContext.runAs(tenantA, null)).isInstanceOf(NullPointerException.class);
    }
}
