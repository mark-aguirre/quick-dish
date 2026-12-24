package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The arithmetic one bill is settled by. Mixed tender is this row counted up, so these are the sums every
 * allocation-aware receipt, refund and X-read is derived from: what is owed, what has arrived, and whether the
 * subject may be released.
 */
class SettlementArithmeticTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-03-23T04:00:00Z");

    @Test
    void aNewBillOwesTheWholeAmountAndHasTakenNothing() {
        SubjectSettlement bill = SubjectSettlement.forOrder(TENANT, UUID.randomUUID(), 45_000, NOW);

        assertThat(bill.getAmountDueCentavos()).isEqualTo(45_000);
        assertThat(bill.getSettledCentavos()).isZero();
        assertThat(bill.remainingCentavos()).isEqualTo(45_000);
        assertThat(bill.getStatus()).isEqualTo(SettlementStatus.OPEN);
    }

    @Test
    void aBillThatOwesNothingIsSettledBeforeAnybodyPays() {
        // A subject whose amount due is zero is released with no payment at all, so it is created settled rather
        // than waiting for a tender that will never come.
        SubjectSettlement bill = SubjectSettlement.forShare(TENANT, UUID.randomUUID(), 0, NOW);

        assertThat(bill.getStatus()).isEqualTo(SettlementStatus.SETTLED);
        assertThat(bill.remainingCentavos()).isZero();
    }

    @Test
    void severalTendersAddUpAndOnlyTheLastOneSettlesTheBill() {
        SubjectSettlement bill = SubjectSettlement.forOrder(TENANT, UUID.randomUUID(), 45_000, NOW);

        bill.allocate(20_000, NOW);

        // Money arrived for part of the bill: the tender is real, the sale is not paid for, and nothing is
        // released. This is the state a part-paid receipt would misstate, which is why the receipt gate reads it.
        assertThat(bill.getSettledCentavos()).isEqualTo(20_000);
        assertThat(bill.remainingCentavos()).isEqualTo(25_000);
        assertThat(bill.getStatus()).isEqualTo(SettlementStatus.OPEN);

        bill.allocate(25_000, NOW);

        assertThat(bill.getSettledCentavos()).isEqualTo(45_000);
        assertThat(bill.remainingCentavos()).isZero();
        assertThat(bill.getStatus()).isEqualTo(SettlementStatus.SETTLED);
    }

    @Test
    void centavoTendersSettleExactlyWithNoRoundingLeftOver() {
        // Three uneven thirds of PHP 100.00. Money is whole centavos everywhere in this product, so the three
        // have to reach the amount due exactly rather than within a centavo of it.
        SubjectSettlement bill = SubjectSettlement.forOrder(TENANT, UUID.randomUUID(), 10_000, NOW);

        bill.allocate(3_333, NOW);
        bill.allocate(3_333, NOW);
        bill.allocate(3_334, NOW);

        assertThat(bill.remainingCentavos()).isZero();
        assertThat(bill.getStatus()).isEqualTo(SettlementStatus.SETTLED);
    }

    @Test
    void oneSubjectIsNamedAndNeverBoth() {
        UUID orderId = UUID.randomUUID();
        UUID shareId = UUID.randomUUID();

        SubjectSettlement order = SubjectSettlement.forOrder(TENANT, orderId, 1_000, NOW);
        SubjectSettlement share = SubjectSettlement.forShare(TENANT, shareId, 1_000, NOW);

        assertThat(order.getOrderId()).isEqualTo(orderId);
        assertThat(order.getTabShareId()).isNull();
        assertThat(share.getTabShareId()).isEqualTo(shareId);
        assertThat(share.getOrderId()).isNull();
        assertThat(order.tenantId()).isEqualTo(TENANT);
    }
}
