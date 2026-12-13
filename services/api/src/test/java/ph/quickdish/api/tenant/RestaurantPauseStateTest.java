package ph.quickdish.api.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * The pause switch as a state machine. The triple it writes
 * ({@code accepting_orders}, {@code ordering_paused_at}, {@code ordering_pause_note}) is the one the database's
 * {@code restaurants_pause_state_consistent} check also enforces, so the two can never disagree.
 */
class RestaurantPauseStateTest {

    private static final Instant FIRST = Instant.parse("2026-12-11T11:42:00Z");
    private static final Instant LATER = Instant.parse("2026-12-11T13:12:00Z");

    private static Restaurant restaurant() {
        return Restaurant.create("casa-verde", "Casa Verde");
    }

    /** The predicate of the database check constraint, so a half-set pause state fails here too. */
    private static boolean consistent(Restaurant restaurant) {
        OrderingState state = restaurant.orderingState();
        return state.acceptingOrders()
                ? state.pausedAt() == null && state.note() == null
                : state.pausedAt() != null;
    }

    @Test
    void aNewRestaurantTakesOrdersWithNoPauseStateAtAll() {
        Restaurant restaurant = restaurant();

        assertThat(restaurant.isAcceptingOrders()).isTrue();
        assertThat(restaurant.getOrderingPausedAt()).isNull();
        assertThat(restaurant.getOrderingPauseNote()).isNull();
        assertThat(consistent(restaurant)).isTrue();
    }

    @Test
    void pausingStopsOrdersAndRecordsWhenAndWhy() {
        Restaurant restaurant = restaurant();

        restaurant.pauseOrdering("Back in 15 minutes.", FIRST);

        OrderingState state = restaurant.orderingState();
        assertThat(state.acceptingOrders()).isFalse();
        assertThat(state.pausedAt()).isEqualTo(FIRST);
        assertThat(state.note()).isEqualTo("Back in 15 minutes.");
        assertThat(state.pausedAt()).as("kept to the precision the database stores")
                .isEqualTo(state.pausedAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        assertThat(consistent(restaurant)).isTrue();
    }

    @Test
    void pausingAgainKeepsTheOriginalTimeButTakesTheLatestNote() {
        Restaurant restaurant = restaurant();
        restaurant.pauseOrdering("Back in 15 minutes.", FIRST);

        restaurant.pauseOrdering("Back at 9pm.", LATER);

        assertThat(restaurant.getOrderingPausedAt()).as("the switch is idempotent").isEqualTo(FIRST);
        assertThat(restaurant.getOrderingPauseNote()).isEqualTo("Back at 9pm.");
        assertThat(consistent(restaurant)).isTrue();
    }

    @Test
    void aBlankNoteIsNoNoteAtAll() {
        Restaurant restaurant = restaurant();

        restaurant.pauseOrdering("   ", FIRST);

        assertThat(restaurant.getOrderingPauseNote()).isNull();
        assertThat(consistent(restaurant)).as("the database refuses a blank note too").isTrue();
    }

    @Test
    void resumingClearsBothTheTimeAndTheNote() {
        Restaurant restaurant = restaurant();
        restaurant.pauseOrdering("Back in 15 minutes.", FIRST);

        restaurant.resumeOrdering();

        assertThat(restaurant.isAcceptingOrders()).isTrue();
        assertThat(restaurant.getOrderingPausedAt()).isNull();
        assertThat(restaurant.getOrderingPauseNote()).isNull();
        assertThat(consistent(restaurant)).isTrue();
    }

    @Test
    void resumingAnOpenRestaurantChangesNothing() {
        Restaurant restaurant = restaurant();

        restaurant.resumeOrdering();
        restaurant.resumeOrdering();

        assertThat(restaurant.isAcceptingOrders()).isTrue();
        assertThat(consistent(restaurant)).isTrue();
    }

    @Test
    void everyStepOfAPauseAndResumeCycleSatisfiesTheDatabaseCheck() {
        Restaurant restaurant = restaurant();

        for (int round = 0; round < 3; round++) {
            restaurant.pauseOrdering(round == 1 ? null : "Kitchen is catching up.", FIRST);
            assertThat(consistent(restaurant)).as("paused in round %d", round).isTrue();
            restaurant.pauseOrdering("Still catching up.", LATER);
            assertThat(consistent(restaurant)).as("re-paused in round %d", round).isTrue();
            restaurant.resumeOrdering();
            assertThat(consistent(restaurant)).as("resumed in round %d", round).isTrue();
        }
    }

    @Test
    void thePauseTimeIsKeptAtThePrecisionTheDatabaseStoresSoAReadAnswersTheSameInstant() {
        Restaurant restaurant = restaurant();

        restaurant.pauseOrdering(null, Instant.parse("2026-12-11T11:42:00.850339600Z"));

        assertThat(restaurant.getOrderingPausedAt()).isEqualTo(Instant.parse("2026-12-11T11:42:00.850339Z"));
    }

    @Test
    void pausingWithoutAnInstantIsAProgrammingError() {
        assertThatThrownBy(() -> restaurant().pauseOrdering("note", null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void theDefaultStateUsedWhenNothingIsStoredTakesOrders() {
        OrderingState state = OrderingState.accepting(FIRST);

        assertThat(state.acceptingOrders()).isTrue();
        assertThat(state.pausedAt()).isNull();
        assertThat(state.note()).isNull();
        assertThat(state.updatedAt()).isEqualTo(FIRST);
    }
}
