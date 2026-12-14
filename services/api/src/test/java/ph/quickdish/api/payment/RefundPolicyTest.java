package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Map;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.time.BusinessZone;
import ph.quickdish.api.payment.RefundProperties.Method;

/**
 * The per-method refund policy: the documented windows, the margin that shortens each of them, the capability
 * flags, and the one method whose partial refunds start the day after payment. Every boundary is evaluated in
 * {@code Asia/Manila}, which is the only business time zone this product has.
 */
class RefundPolicyTest {

    private static final Instant PAID = manila(LocalDate.of(2026, 3, 23), LocalTime.of(19, 30));

    // ------------------------------------------------------------------------------ the documented defaults

    @Test
    void theDefaultTableIsExactlyWhatTheProviderDocumentationSays() {
        Map<String, Method> methods = RefundFixtures.properties().methods();

        assertThat(methods.keySet()).containsExactlyInAnyOrder("card", "gcash", "paymaya", "qrph", "unknown");
        assertThat(methods.get("card").window()).isEqualTo(Duration.ofDays(60));
        assertThat(methods.get("gcash").window()).isEqualTo(Duration.ofDays(180));
        assertThat(methods.get("paymaya").window()).isEqualTo(Duration.ofDays(365));
        assertThat(methods.get("qrph").window()).isEqualTo(Duration.ofDays(30));
        assertThat(methods.get("unknown").window()).isEqualTo(Duration.ofDays(30));
        assertThat(methods.values()).allSatisfy(method -> {
            assertThat(method.refundable()).isTrue();
            assertThat(method.partial()).isTrue();
        });
        // Maya is the one method whose partial refunds start the day after payment.
        assertThat(methods.get("paymaya").partialOnDayOfPayment()).isFalse();
        assertThat(methods.get("card").partialOnDayOfPayment()).isTrue();
        assertThat(methods.get("gcash").partialOnDayOfPayment()).isTrue();
        assertThat(methods.get("qrph").partialOnDayOfPayment()).isTrue();
        assertThat(methods.get("unknown").partialOnDayOfPayment()).isTrue();
    }

    @Test
    void aMethodTheProviderNeverReportedFallsBackToTheTightestWindowAndStillAllowsPartialRefunds() {
        RefundPolicy policy = RefundFixtures.policy();

        assertThat(policy.forMethod(null)).isEqualTo(RefundFixtures.properties().methods().get("unknown"));
        assertThat(policy.forMethod("something_new"))
                .isEqualTo(RefundFixtures.properties().methods().get("unknown"));
        assertThat(policy.isRefundable(null)).isTrue();
        assertThat(policy.allowsPartial(null, PAID, PAID)).isTrue();
        assertThat(policy.isWithinWindow(null, PAID, PAID.plus(Duration.ofDays(27)))).isTrue();
        assertThat(policy.isWithinWindow(null, PAID, PAID.plus(Duration.ofDays(29)))).isFalse();
    }

    @Test
    void theStoredMethodIsMatchedWithoutRegardToCase() {
        RefundPolicy policy = RefundFixtures.policy();

        assertThat(policy.forMethod("GCASH").window()).isEqualTo(Duration.ofDays(180));
        assertThat(policy.forMethod("PayMaya").partialOnDayOfPayment()).isFalse();
    }

    // -------------------------------------------------------------------------------- the window and margin

    @Test
    void theWindowClosesTheMarginEarlyAtTheBoundaryExactly() {
        RefundPolicy policy = RefundFixtures.policy();
        Instant lastAllowed = PAID.plus(Duration.ofDays(60)).minus(Duration.ofDays(2));

        assertThat(policy.isWithinWindow("card", PAID, lastAllowed)).isTrue();
        assertThat(policy.isWithinWindow("card", PAID, lastAllowed.plusSeconds(1))).isFalse();
        assertThat(policy.isWithinWindow("card", PAID, lastAllowed.minusSeconds(1))).isTrue();
        assertThat(policy.isWithinWindow("card", PAID, PAID)).isTrue();
    }

    @Test
    void aLongerMarginClosesEveryWindowEarlier() {
        RefundPolicy tight = RefundFixtures.policy(new RefundProperties(Duration.ofDays(10),
                RefundProperties.ABSOLUTE_AMOUNT_BOUND, RefundProperties.ABSOLUTE_AMOUNT_BOUND,
                Duration.ofSeconds(5), Duration.ofMinutes(5), 8, Duration.ofHours(24), Duration.ofSeconds(30),
                RefundProperties.Caps.defaults(), RefundProperties.Reconciliation.defaults(), null, null));

        assertThat(tight.isWithinWindow("qrph", PAID, PAID.plus(Duration.ofDays(19)))).isTrue();
        assertThat(tight.isWithinWindow("qrph", PAID, PAID.plus(Duration.ofDays(21)))).isFalse();
    }

    @Test
    void aMethodWhoseWindowIsNotLongerThanTheMarginStopsTheBoot() {
        assertThatThrownBy(() -> RefundFixtures.withMethods(
                Map.of("card", Method.of(Duration.ofDays(2)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.refund.methods.card.window")
                .hasMessageContaining("window-margin");
    }

    @Test
    void theUnknownMethodEntryCannotBeConfiguredAway() {
        // It is merged over the defaults, so it can be replaced but never removed.
        assertThat(RefundFixtures.withMethods(Map.of("unknown", Method.of(Duration.ofDays(7))))
                .methods().get("unknown").window()).isEqualTo(Duration.ofDays(7));
        assertThat(RefundFixtures.withMethods(Map.of("card", Method.of(Duration.ofDays(7))))
                .methods()).containsKey("unknown");
    }

    // ----------------------------------------------------------------------------- the capability flags

    @Test
    void aMethodConfiguredAsNotRefundableIsRefusedWhileTheRestAreNot() {
        RefundProperties properties = RefundFixtures.withMethods(
                Map.of("qrph", new Method(Duration.ofDays(30), false, true, true)));
        RefundPolicy policy = RefundFixtures.policy(properties);

        assertThat(policy.isRefundable("qrph")).isFalse();
        assertThat(policy.isRefundable("card")).isTrue();
        assertThat(policy.isRefundable("gcash")).isTrue();
        assertThat(policy.isRefundable("paymaya")).isTrue();
    }

    @Test
    void aFullRefundOnlyMethodNeverAllowsAPartialOneOnAnyDay() {
        RefundPolicy policy = RefundFixtures.policy(RefundFixtures.withMethods(
                Map.of("card", new Method(Duration.ofDays(60), true, false, true))));

        assertThat(policy.allowsPartial("card", PAID, PAID)).isFalse();
        assertThat(policy.allowsPartial("card", PAID, PAID.plus(Duration.ofDays(5)))).isFalse();
    }

    // --------------------------------------------------------------- the Maya rule, asserted both ways round

    @Test
    void aFullMayaRefundIsAllowedOnTheDayOfPaymentAndStillAllowedFiveDaysLater() {
        RefundPolicy policy = RefundFixtures.policy();

        // A full refund is not a partial one, so the same-day restriction never reaches it: the window decides.
        assertThat(policy.isRefundable("paymaya")).isTrue();
        assertThat(policy.isWithinWindow("paymaya", PAID, PAID)).isTrue();
        assertThat(policy.isWithinWindow("paymaya", PAID, PAID.plus(Duration.ofDays(5)))).isTrue();
    }

    @Test
    void aPartialMayaRefundIsRefusedOnTheDayOfPaymentAndAllowedOneMinuteAfterMidnight() {
        RefundPolicy policy = RefundFixtures.policy();

        assertThat(policy.allowsPartial("paymaya", PAID, PAID)).isFalse();
        // 23:59 Manila on the day of payment is still the day of payment.
        assertThat(policy.allowsPartial("paymaya", PAID,
                manila(LocalDate.of(2026, 3, 23), LocalTime.of(23, 59)))).isFalse();
        // 00:01 Manila the next day is not, even though it is still 23 March in UTC.
        Instant justAfterMidnight = manila(LocalDate.of(2026, 3, 24), LocalTime.of(0, 1));
        assertThat(justAfterMidnight.atZone(java.time.ZoneOffset.UTC).getDayOfMonth()).isEqualTo(23);
        assertThat(policy.allowsPartial("paymaya", PAID, justAfterMidnight)).isTrue();
    }

    @Test
    void theMayaBoundaryIsTheManilaCalendarDayAndNotATwentyFourHourGap() {
        RefundPolicy policy = RefundFixtures.policy();
        Instant paidJustBeforeMidnight = manila(LocalDate.of(2026, 3, 23), LocalTime.of(23, 50));

        // Twenty minutes later is a different calendar day, so a partial refund is allowed.
        assertThat(policy.allowsPartial("paymaya", paidJustBeforeMidnight,
                paidJustBeforeMidnight.plus(Duration.ofMinutes(20)))).isTrue();
        // Twenty-three hours after an early-morning payment is still the same calendar day, so it is not.
        Instant paidEarly = manila(LocalDate.of(2026, 3, 23), LocalTime.of(0, 30));
        assertThat(policy.allowsPartial("paymaya", paidEarly, paidEarly.plus(Duration.ofHours(23)))).isFalse();
    }

    private static Instant manila(LocalDate date, LocalTime time) {
        return ZonedDateTime.of(date, time, BusinessZone.ID).toInstant();
    }
}
