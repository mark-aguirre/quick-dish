package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.ordering.OrderActionReason;

/**
 * Every shape rule of §6.10 on a money request, and the one property all of their messages share: a refusal names
 * the field it is about and never echoes the value it rejected.
 */
class RefundRequestValidationTest {

    private static final UUID KEY = UUID.fromString("7f8f1a2b-3c4d-4e5f-8a9b-0c1d2e3f4a5b");
    private static final UUID LINE = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final String MARKER = "a-value-no-message-may-echo-91c7";

    // ------------------------------------------------------------------------------------ the required fields

    @Test
    void theCallerKeyIsRequired() {
        assertThatThrownBy(() -> new RefundRequestCommand(null, 1, OrderActionReason.WRONG_ORDER, null,
                RefundMode.FULL, null, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void theReasonAndModeAreRequiredAndAreNamedWhenTheyAreMissing() {
        assertThat(badRequest(() -> new RefundRequestCommand(KEY, 1, null, null, RefundMode.FULL, null, null)))
                .isEqualTo("reasonCode is required.");
        assertThat(badRequest(() -> new RefundRequestCommand(KEY, 1, OrderActionReason.WRONG_ORDER, null, null,
                null, null)))
                .isEqualTo("mode is required.");
    }

    @Test
    void aNegativeExpectedVersionIsRefusedAndZeroIsNot() {
        assertThat(badRequest(() -> new RefundRequestCommand(KEY, -1, OrderActionReason.WRONG_ORDER, null,
                RefundMode.FULL, null, null)))
                .isEqualTo("expectedVersion must be 0 or more.");
        assertThat(new RefundRequestCommand(KEY, 0, OrderActionReason.WRONG_ORDER, null, RefundMode.FULL, null,
                null).expectedVersion()).isZero();
    }

    // -------------------------------------------------------------------------------------------- the note

    @Test
    void aNoteIsRequiredForOtherAndOptionalForEveryOtherReason() {
        assertThat(badRequest(() -> command(OrderActionReason.OTHER, null, RefundMode.FULL, null, null)))
                .isEqualTo("note is required when reasonCode is OTHER.");
        assertThat(badRequest(() -> command(OrderActionReason.OTHER, "   ", RefundMode.FULL, null, null)))
                .isEqualTo("note is required when reasonCode is OTHER.");
        assertThat(command(OrderActionReason.OTHER, " the diner changed their mind ", RefundMode.FULL, null, null)
                .note()).isEqualTo("the diner changed their mind");
    }

    @ParameterizedTest
    @EnumSource(value = OrderActionReason.class, names = "OTHER", mode = EnumSource.Mode.EXCLUDE)
    void aMissingNoteIsKeptAsNullRatherThanAsAnEmptyString(OrderActionReason reason) {
        assertThat(command(reason, null, RefundMode.FULL, null, null).note()).isNull();
        assertThat(command(reason, "", RefundMode.FULL, null, null).note()).isNull();
        assertThat(command(reason, "  ", RefundMode.FULL, null, null).note()).isNull();
    }

    @Test
    void aNoteLongerThanTheLimitIsRefusedWithoutBeingEchoed() {
        String tooLong = MARKER.repeat(40);
        assertThat(tooLong.length()).isGreaterThan(RefundNotes.NOTE_MAX);

        String message = badRequest(() -> command(OrderActionReason.WRONG_ORDER, tooLong, RefundMode.FULL, null,
                null));
        assertThat(message).isEqualTo("note must be at most 280 characters.").doesNotContain(MARKER);
        assertThat(command(OrderActionReason.WRONG_ORDER, "x".repeat(RefundNotes.NOTE_MAX), RefundMode.FULL, null,
                null).note()).hasSize(RefundNotes.NOTE_MAX);
    }

    @ParameterizedTest
    @ValueSource(strings = {"line\none", "tab\there", "bell\u0007", "null\u0000byte"})
    void aNoteWithControlCharactersIsRefusedWithoutBeingEchoed(String note) {
        assertThat(badRequest(() -> command(OrderActionReason.WRONG_ORDER, note, RefundMode.FULL, null, null)))
                .isEqualTo("note must not contain control characters.");
    }

    // ------------------------------------------------------------------------------------------- the amount

    @Test
    void anAmountIsRequiredForAmountModeAndForbiddenForTheOthers() {
        assertThat(badRequest(() -> command(OrderActionReason.WRONG_ORDER, null, RefundMode.AMOUNT, null, null)))
                .isEqualTo("amountCentavos is required when mode is AMOUNT.");
        assertThat(badRequest(() -> command(OrderActionReason.WRONG_ORDER, null, RefundMode.FULL, 10_000L, null)))
                .isEqualTo("amountCentavos is only allowed when mode is AMOUNT.");
        assertThat(badRequest(() -> command(OrderActionReason.WRONG_ORDER, null, RefundMode.LINES, 10_000L,
                List.of(new RefundRequestCommand.Line(LINE, 1)))))
                .isEqualTo("amountCentavos is only allowed when mode is AMOUNT.");
    }

    @ParameterizedTest
    @ValueSource(longs = {Long.MIN_VALUE, -1, 0, 1, 99, RefundProperties.ABSOLUTE_AMOUNT_BOUND + 1, Long.MAX_VALUE})
    void anAmountOutsideTheProviderMinimumAndTheArithmeticGuardIsRefused(long amountCentavos) {
        assertThat(badRequest(() -> command(OrderActionReason.WRONG_ORDER, null, RefundMode.AMOUNT, amountCentavos,
                null)))
                .isEqualTo("amountCentavos must be between 100 and 2000000000.");
    }

    @Test
    void bothEndsOfTheAmountRangeAreAccepted() {
        assertThat(command(OrderActionReason.WRONG_ORDER, null, RefundMode.AMOUNT, 100L, null).amountCentavos())
                .isEqualTo(100);
        assertThat(command(OrderActionReason.WRONG_ORDER, null, RefundMode.AMOUNT,
                RefundProperties.ABSOLUTE_AMOUNT_BOUND, null).amountCentavos())
                .isEqualTo(RefundProperties.ABSOLUTE_AMOUNT_BOUND);
    }

    // -------------------------------------------------------------------------------------------- the lines

    @Test
    void linesAreRequiredForLineModeAndForbiddenForTheOthers() {
        assertThat(badRequest(() -> command(OrderActionReason.WRONG_ORDER, null, RefundMode.LINES, null, null)))
                .isEqualTo("lines is required when mode is LINES.");
        assertThat(badRequest(() -> command(OrderActionReason.WRONG_ORDER, null, RefundMode.LINES, null,
                List.of()))).isEqualTo("lines is required when mode is LINES.");
        assertThat(badRequest(() -> command(OrderActionReason.WRONG_ORDER, null, RefundMode.FULL, null,
                List.of(new RefundRequestCommand.Line(LINE, 1)))))
                .isEqualTo("lines is only allowed when mode is LINES.");
    }

    @Test
    void aFullOrAmountRequestWithNoLinesKeepsAnEmptyListRatherThanNull() {
        assertThat(command(OrderActionReason.WRONG_ORDER, null, RefundMode.FULL, null, null).lines()).isEmpty();
        assertThat(command(OrderActionReason.WRONG_ORDER, null, RefundMode.AMOUNT, 100L, List.of()).lines())
                .isEmpty();
    }

    @Test
    void aLineNeedsAnIdAndAWholeQuantityInsideTheOrderLinesOwnBound() {
        assertThat(badRequest(() -> new RefundRequestCommand.Line(null, 1)))
                .isEqualTo("lines[].orderItemId is required.");
        assertThat(badRequest(() -> new RefundRequestCommand.Line(LINE, 0)))
                .isEqualTo("lines[].quantity must be between 1 and 99.");
        assertThat(badRequest(() -> new RefundRequestCommand.Line(LINE, -1)))
                .isEqualTo("lines[].quantity must be between 1 and 99.");
        assertThat(badRequest(() -> new RefundRequestCommand.Line(LINE, RefundRequestCommand.MAX_QUANTITY + 1)))
                .isEqualTo("lines[].quantity must be between 1 and 99.");
        assertThat(new RefundRequestCommand.Line(LINE, RefundRequestCommand.MAX_QUANTITY).quantity())
                .isEqualTo(99);
    }

    @Test
    void aLineNamedTwiceIsRefusedWithoutItsIdBeingEchoed() {
        List<RefundRequestCommand.Line> twice = List.of(new RefundRequestCommand.Line(LINE, 1),
                new RefundRequestCommand.Line(LINE, 2));

        String message = badRequest(() -> command(OrderActionReason.WRONG_ORDER, null, RefundMode.LINES, null,
                twice));
        assertThat(message).isEqualTo("lines must name each line once.").doesNotContain(LINE.toString());
    }

    @Test
    void moreLinesThanAnOrderCanHoldIsRefused() {
        List<RefundRequestCommand.Line> tooMany = new ArrayList<>(IntStream
                .range(0, RefundRequestCommand.MAX_LINES + 1)
                .mapToObj(index -> new RefundRequestCommand.Line(UUID.randomUUID(), 1))
                .toList());

        assertThat(badRequest(() -> command(OrderActionReason.WRONG_ORDER, null, RefundMode.LINES, null, tooMany)))
                .isEqualTo("lines must hold at most 50 entries.");
        assertThat(command(OrderActionReason.WRONG_ORDER, null, RefundMode.LINES, null,
                tooMany.subList(0, RefundRequestCommand.MAX_LINES)).lines())
                .hasSize(RefundRequestCommand.MAX_LINES);
    }

    @Test
    void theStoredLinesAreACopySoALaterChangeToTheCallersListCannotMoveThem() {
        List<RefundRequestCommand.Line> mutable = new ArrayList<>();
        mutable.add(new RefundRequestCommand.Line(LINE, 1));
        RefundRequestCommand command = command(OrderActionReason.WRONG_ORDER, null, RefundMode.LINES, null,
                mutable);

        mutable.add(new RefundRequestCommand.Line(UUID.randomUUID(), 5));

        assertThat(command.lines()).hasSize(1);
    }

    // ------------------------------------------------------------------------------------------ the statuses

    @Test
    void everyShapeRefusalIsABadRequestRatherThanAConflictAboutMoney() {
        ApiProblemException refusal = (ApiProblemException) assertThatThrownBy(
                () -> command(OrderActionReason.WRONG_ORDER, null, RefundMode.AMOUNT, 99L, null)).actual();

        assertThat(refusal.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(refusal.problemCode()).isNull();
    }

    private static RefundRequestCommand command(OrderActionReason reason, String note, RefundMode mode,
            Long amountCentavos, List<RefundRequestCommand.Line> lines) {
        return new RefundRequestCommand(KEY, 3, reason, note, mode, amountCentavos, lines);
    }

    private static String badRequest(org.junit.jupiter.api.function.ThrowingSupplier<Object> request) {
        return ((ApiProblemException) assertThatThrownBy(request::get)
                .isInstanceOf(ApiProblemException.class).actual()).getMessage();
    }
}
