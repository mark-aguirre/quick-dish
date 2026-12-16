package ph.quickdish.api.tab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Every move a bill and a share may make, and every one they may not. The database enforces the share rule again
 * with a trigger, so this covers the half a caller sees: the sentence it gets back.
 */
class TabStateTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-12-16T12:00:00Z");

    private static Tab openTab() {
        return Tab.open(TENANT, UUID.randomUUID(), UUID.randomUUID(), "Table 4", "Kanto Freestyle",
                LocalDate.of(2026, 12, 16), 7, 1_000, new byte[32],
                new EncryptedValue(1, new byte[12], new byte[48]), NOW);
    }

    @Test
    @DisplayName("a tab opens with nothing owed and nothing paid")
    void opensEmpty() {
        Tab tab = openTab();

        assertThat(tab.getStatus()).isEqualTo(TabStatus.OPEN);
        assertThat(tab.getAmountDueCentavos()).isZero();
        assertThat(tab.getPaidCentavos()).isZero();
        assertThat(tab.getUnpaidCentavos()).isZero();
        assertThat(tab.getClosedReason()).isNull();
        assertThat(tab.getTabNumber()).isEqualTo(7);
    }

    @Test
    @DisplayName("an open tab takes a running total; a settling one has it frozen")
    void theRunningTotalIsFrozenBySettling() {
        Tab tab = openTab();
        tab.recordRunningTotal(110_000, NOW);
        assertThat(tab.getAmountDueCentavos()).isEqualTo(110_000);

        tab.startSettling(110_000, NOW);

        assertThat(tab.getStatus()).isEqualTo(TabStatus.SETTLING);
        assertThatThrownBy(() -> tab.recordRunningTotal(120_000, NOW))
                .as("the amount a diner is looking at must stay the amount they owe")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("a cancelled plan reopens the tab for more rounds")
    void aCancelledPlanReopensTheTab() {
        Tab tab = openTab();
        tab.startSettling(110_000, NOW);

        tab.reopen(110_000, NOW);

        assertThat(tab.getStatus()).isEqualTo(TabStatus.OPEN);
        assertThatThrownBy(() -> tab.reopen(110_000, NOW)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("closing records why and what was left unpaid")
    void closingRecordsWhyAndWhatIsOwed() {
        Tab tab = openTab();
        tab.recordRunningTotal(110_000, NOW);
        tab.startSettling(110_000, NOW);
        tab.recordPaid(27_500, NOW);

        tab.close(TabCloseReason.WALKOUT, UUID.randomUUID(), 82_500, NOW);

        assertThat(tab.getStatus()).isEqualTo(TabStatus.CLOSED);
        assertThat(tab.getClosedReason()).isEqualTo(TabCloseReason.WALKOUT);
        assertThat(tab.getClosedAt()).isEqualTo(NOW);
        assertThat(tab.getPaidCentavos()).as("the money that did arrive stays counted").isEqualTo(27_500);
        assertThat(tab.getUnpaidCentavos()).isEqualTo(82_500);
    }

    @Test
    @DisplayName("a closed tab is terminal: it cannot be closed again or moved")
    void aClosedTabIsTerminal() {
        Tab tab = openTab();
        tab.close(TabCloseReason.STAFF_CLOSED, UUID.randomUUID(), 0, NOW);

        assertThatThrownBy(() -> tab.close(TabCloseReason.WALKOUT, UUID.randomUUID(), 0, NOW))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> tab.moveTo(UUID.randomUUID(), "Table 9", NOW))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("closing is reachable from settling, which is the partly-paid walkout")
    void closingIsReachableFromSettling() {
        Tab tab = openTab();
        tab.recordRunningTotal(110_000, NOW);
        tab.startSettling(110_000, NOW);

        tab.close(TabCloseReason.WALKOUT, UUID.randomUUID(), 110_000, NOW);

        assertThat(tab.getStatus()).isEqualTo(TabStatus.CLOSED);
    }

    @Test
    @DisplayName("a move takes the bill and clears nothing else")
    void aMoveRewritesTheTable() {
        Tab tab = openTab();
        UUID target = UUID.randomUUID();

        tab.moveTo(target, "Table 9", NOW);

        assertThat(tab.getTableId()).isEqualTo(target);
        assertThat(tab.getTableLabel()).isEqualTo("Table 9");
        assertThat(tab.getStatus()).isEqualTo(TabStatus.OPEN);
    }

    @Test
    @DisplayName("activity clears the abandoned flag; the flag itself voids nothing")
    void activityClearsTheFlag() {
        Tab tab = openTab();
        tab.flag(NOW);
        assertThat(tab.getFlaggedAt()).isEqualTo(NOW);
        assertThat(tab.getStatus()).as("a flag is a prompt for a person, never a void")
                .isEqualTo(TabStatus.OPEN);

        tab.recordRunningTotal(50_000, NOW);

        assertThat(tab.getFlaggedAt()).isNull();
    }

    @ParameterizedTest(name = "{0} is live unless it is closed")
    @EnumSource(TabStatus.class)
    void onlyAClosedTabIsNotLive(TabStatus status) {
        assertThat(status.isLive()).isEqualTo(status != TabStatus.CLOSED);
    }
}
