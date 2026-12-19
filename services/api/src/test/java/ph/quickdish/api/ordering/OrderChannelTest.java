package ph.quickdish.api.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * The two money rules the channel decides: a takeout sale carries no service charge, and a staff-entered order
 * names its author while a diner's does not.
 */
class OrderChannelTest {

    @Test
    void thereAreExactlyThreeChannels() {
        assertThat(OrderChannel.values())
                .containsExactly(OrderChannel.DINE_IN_QR, OrderChannel.DINE_IN_STAFF, OrderChannel.TAKEOUT);
    }

    @Test
    void onlyTakeoutCarriesNoServiceCharge() {
        assertThat(OrderChannel.DINE_IN_QR.carriesServiceCharge()).isTrue();
        assertThat(OrderChannel.DINE_IN_STAFF.carriesServiceCharge()).isTrue();
        assertThat(OrderChannel.TAKEOUT.carriesServiceCharge()).isFalse();
    }

    @Test
    void onlyAQrOrderHasNoAuthor() {
        assertThat(OrderChannel.DINE_IN_QR.isStaffEntered()).isFalse();
        assertThat(OrderChannel.DINE_IN_STAFF.isStaffEntered()).isTrue();
        assertThat(OrderChannel.TAKEOUT.isStaffEntered()).isTrue();
    }

    @Test
    void onlyTakeoutNamesNoTable() {
        assertThat(OrderChannel.DINE_IN_QR.namesATable()).isTrue();
        assertThat(OrderChannel.DINE_IN_STAFF.namesATable()).isTrue();
        assertThat(OrderChannel.TAKEOUT.namesATable()).isFalse();
    }

    @Test
    void anUnknownNameIsNotAChannel() {
        assertThat(OrderChannel.parse("TAKEOUT")).contains(OrderChannel.TAKEOUT);
        assertThat(OrderChannel.parse("DELIVERY")).isEmpty();
        assertThat(OrderChannel.parse(null)).isEmpty();
    }
}
