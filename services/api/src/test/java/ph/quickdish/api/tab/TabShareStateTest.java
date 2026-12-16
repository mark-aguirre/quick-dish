package ph.quickdish.api.tab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * A share's lifecycle is forward-only and {@code PAID} is terminal, because a refund is money rather than a status.
 * The database enforces the same rule with a trigger; this covers what a caller sees when it tries anyway.
 */
class TabShareStateTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-12-16T12:00:00Z");

    private static TabShare plannedShare() {
        return TabShare.planned(TENANT, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1,
                "Share 2 of 4", null, null, "7-S2", 40_000, 0, 40_000, 4_000, 44_000, null, null, NOW);
    }

    @Test
    @DisplayName("a planned share owes its payable plus its charge and has no receipt yet")
    void aPlannedShareIsPayable() {
        TabShare share = plannedShare();

        assertThat(share.getStatus()).isEqualTo(TabShareStatus.PLANNED);
        assertThat(share.getStatus().isPayable()).isTrue();
        assertThat(share.getAmountDueCentavos()).isEqualTo(44_000);
        assertThat(share.getPaymentReference()).isEqualTo("7-S2");
        assertThat(share.getPaidAt()).isNull();
    }

    @Test
    @DisplayName("a share is priced once and never repriced")
    void aShareIsPricedOnce() {
        TabShare share = plannedShare();
        UUID snapshot = UUID.randomUUID();
        share.attachCalculation(snapshot, null, NOW);

        assertThat(share.getCalculationSnapshotId()).isEqualTo(snapshot);
        assertThatThrownBy(() -> share.attachCalculation(UUID.randomUUID(), null, NOW))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("paying then paid is the ordinary path, and paid is terminal")
    void payingThenPaidIsTerminal() {
        TabShare share = plannedShare();

        share.startPaying(NOW);
        assertThat(share.getStatus()).isEqualTo(TabShareStatus.PAYING);

        share.markPaid(NOW);
        assertThat(share.getStatus()).isEqualTo(TabShareStatus.PAID);
        assertThat(share.getPaidAt()).isEqualTo(NOW);
        assertThat(share.getStatus().isPayable()).isFalse();

        assertThatThrownBy(() -> share.markVoid(NOW))
                .as("money that arrived is unmade by a refund and nothing else")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("a void is reachable from planned and from paying")
    void voidIsReachableFromBothUnpaidStates() {
        TabShare planned = plannedShare();
        planned.markVoid(NOW);
        assertThat(planned.getStatus()).isEqualTo(TabShareStatus.VOID);

        TabShare paying = plannedShare();
        paying.startPaying(NOW);
        paying.markVoid(NOW);
        assertThat(paying.getStatus()).isEqualTo(TabShareStatus.VOID);

        assertThatThrownBy(() -> paying.markPaid(NOW))
                .as("a voided share must not settle, even if a provider event arrives for it")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("starting to pay twice is harmless, which is what a repeated tap is")
    void startingToPayTwiceIsHarmless() {
        TabShare share = plannedShare();
        share.startPaying(NOW);
        share.startPaying(NOW);

        assertThat(share.getStatus()).isEqualTo(TabShareStatus.PAYING);
    }

    @ParameterizedTest(name = "{0} to {1} is allowed: {2}")
    @CsvSource({
            "PLANNED, PLANNED, true",
            "PLANNED, PAYING, true",
            "PLANNED, PAID, true",
            "PLANNED, VOID, true",
            "PAYING, PLANNED, false",
            "PAYING, PAID, true",
            "PAYING, VOID, true",
            "PAID, PAYING, false",
            "PAID, VOID, false",
            "PAID, PAID, true",
            "VOID, PAYING, false",
            "VOID, PAID, false",
            "VOID, VOID, true"})
    void theTransitionTableIsForwardOnly(TabShareStatus from, TabShareStatus to, boolean allowed) {
        assertThat(from.canMoveTo(to)).isEqualTo(allowed);
    }
}
