package ph.quickdish.api.identity;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * How many wrong terminal codes a member may type before the terminal stops asking: five in a row, then a
 * five-minute lockout, which {@link LoginThrottle} is the model for.
 *
 * <p>It differs from {@link LoginThrottle} in one way, deliberately. Sign-in counts failures in process memory,
 * because the key is an address and an email that nobody owns. A terminal code belongs to a known member, the
 * counter and the lockout are columns of {@code staff_terminal_credentials}, and the device being guarded is the
 * one most likely to be restarted: a counter kept in memory would hand the next five guesses back for free. This
 * class therefore holds the policy and reads and writes the member's own row, which is what makes a lockout
 * survive a restart and be visible to a manager.
 */
@Component
class TerminalUnlockThrottle {

    /** Five in a row, exactly as sign-in allows. A mistyped PIN is common; five in a row is not. */
    static final int MAX_FAILURES = 5;

    /** Long enough to stop guessing, short enough that a cashier is not sent home. */
    static final Duration LOCKOUT = Duration.ofMinutes(5);

    /** How long this member must wait before the terminal will ask again, or empty when it will ask now. */
    Optional<Duration> blockedFor(StaffTerminalCredential credential, Instant now) {
        Instant until = credential.getLockedUntil();
        if (until == null || !until.isAfter(now)) {
            return Optional.empty();
        }
        return Optional.of(Duration.between(now, until));
    }

    /**
     * Counts one wrong code against this member and locks the terminal once the budget is spent.
     *
     * @return the lockout this failure started, or empty when attempts remain
     */
    Optional<Instant> recordFailure(StaffTerminalCredential credential, Instant now) {
        int failures = credential.getFailedAttempts() + 1;
        if (failures < MAX_FAILURES) {
            credential.recordFailure(failures, null, now);
            return Optional.empty();
        }
        Instant until = now.plus(LOCKOUT);
        // The counter is reset with the lockout, so the member gets a whole budget again when it expires rather
        // than one attempt and another five minutes.
        credential.recordFailure(0, until, now);
        return Optional.of(until);
    }

    /** A correct code clears everything this member owed. */
    void reset(StaffTerminalCredential credential, Instant now) {
        credential.clearFailures(now);
    }
}
