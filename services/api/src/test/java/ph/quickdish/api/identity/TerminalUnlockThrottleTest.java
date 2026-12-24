package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * How many wrong terminal codes a counter may be asked for before it stops asking. The policy matches sign-in —
 * five in a row, then five minutes — and the counter lives on the member's own row rather than in memory, so a
 * terminal that is switched off and on again comes back still locked out.
 */
class TerminalUnlockThrottleTest {

    private static final Instant NOW = Instant.parse("2026-03-23T04:00:00Z");

    private final TerminalUnlockThrottle throttle = new TerminalUnlockThrottle();

    private static StaffTerminalCredential credential() {
        return StaffTerminalCredential.issue(new TenantId(UUID.randomUUID()), UUID.randomUUID(), "digest",
                UUID.randomUUID(), NOW);
    }

    @Test
    void aFreshCredentialIsAskedForTheCodeAtOnce() {
        assertThat(throttle.blockedFor(credential(), NOW)).isEmpty();
    }

    @Test
    void fourWrongCodesStillLeaveTheTerminalAsking() {
        StaffTerminalCredential credential = credential();

        for (int attempt = 1; attempt < TerminalUnlockThrottle.MAX_FAILURES; attempt++) {
            assertThat(throttle.recordFailure(credential, NOW)).as("attempt %d", attempt).isEmpty();
            assertThat(credential.getFailedAttempts()).isEqualTo(attempt);
            assertThat(credential.getLockedUntil()).isNull();
        }
    }

    @Test
    void theFifthWrongCodeLocksTheTerminalForFiveMinutes() {
        StaffTerminalCredential credential = credential();
        for (int attempt = 1; attempt < TerminalUnlockThrottle.MAX_FAILURES; attempt++) {
            throttle.recordFailure(credential, NOW);
        }

        assertThat(throttle.recordFailure(credential, NOW)).contains(NOW.plus(TerminalUnlockThrottle.LOCKOUT));
        assertThat(throttle.blockedFor(credential, NOW)).contains(Duration.ofMinutes(5));
        // The counter is cleared with the lockout, so the wait buys a whole budget back rather than one more
        // guess and another five minutes.
        assertThat(credential.getFailedAttempts()).isZero();
    }

    @Test
    void theTerminalAsksAgainOnceTheLockoutHasPassed() {
        StaffTerminalCredential credential = credential();
        for (int attempt = 0; attempt < TerminalUnlockThrottle.MAX_FAILURES; attempt++) {
            throttle.recordFailure(credential, NOW);
        }

        Instant after = NOW.plus(TerminalUnlockThrottle.LOCKOUT).plusSeconds(1);

        assertThat(throttle.blockedFor(credential, after)).isEmpty();
        assertThat(throttle.recordFailure(credential, after)).as("the budget starts again").isEmpty();
    }

    @Test
    void aCorrectCodeClearsWhatTheMemberOwed() {
        StaffTerminalCredential credential = credential();
        throttle.recordFailure(credential, NOW);
        throttle.recordFailure(credential, NOW);

        throttle.reset(credential, NOW);

        assertThat(credential.getFailedAttempts()).isZero();
        assertThat(credential.getLockedUntil()).isNull();
        assertThat(throttle.blockedFor(credential, NOW)).isEmpty();
    }

    @Test
    void aNewCodeEndsALockout() {
        StaffTerminalCredential credential = credential();
        for (int attempt = 0; attempt < TerminalUnlockThrottle.MAX_FAILURES; attempt++) {
            throttle.recordFailure(credential, NOW);
        }
        UUID manager = UUID.randomUUID();

        // A manager issuing a new code is standing at the terminal, so the lockout has served its purpose.
        credential.replace("another-digest", manager, NOW.plusSeconds(30));

        assertThat(throttle.blockedFor(credential, NOW.plusSeconds(30))).isEmpty();
        assertThat(credential.getSetBy()).isEqualTo(manager);
        assertThat(credential.getCodeDigest()).isEqualTo("another-digest");
    }
}
