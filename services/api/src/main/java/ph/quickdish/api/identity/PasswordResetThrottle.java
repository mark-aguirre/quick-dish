package ph.quickdish.api.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.web.TooManyRequestsException;

/**
 * Limits self-service password-reset requests per client address, restaurant and email, so one caller cannot
 * fill a colleague's mailbox one request at a time under the {@code auth} category's per-minute budget.
 *
 * <p>This is the request-shaped cap. The cap an attacker cannot dodge by changing their address is the
 * per-account one in {@code StaffCredentialService}, counted from the tokens the member already has.
 *
 * <p>The key is a digest, so an over-long email costs fixed memory and no address is ever stored.
 */
@Component
class PasswordResetThrottle {

    static final int MAX_ATTEMPTS = 5;
    static final Duration WINDOW = Duration.ofHours(1);
    private static final int DEFAULT_MAX_KEYS = 10_000;
    private static final Duration PURGE_INTERVAL = Duration.ofMinutes(1);
    private static final String MESSAGE = "Too many password reset requests. Try again later.";

    private final Clock clock;
    private final int maxAttempts;
    private final Duration window;
    private final int maxKeys;
    private final Map<String, Deque<Instant>> attempts = new HashMap<>();
    private Instant lastPurge;

    @Autowired
    PasswordResetThrottle(Clock clock) {
        this(clock, MAX_ATTEMPTS, WINDOW, DEFAULT_MAX_KEYS);
    }

    PasswordResetThrottle(Clock clock, int maxAttempts, Duration window, int maxKeys) {
        this.clock = clock;
        this.maxAttempts = maxAttempts;
        this.window = window;
        this.maxKeys = maxKeys;
        this.lastPurge = clock.instant();
    }

    /**
     * Records a request, or refuses it when this address, restaurant and email have used up the window.
     *
     * @throws TooManyRequestsException with a {@code Retry-After} when the window is exhausted
     */
    synchronized void checkAndRecord(String clientIp, String restaurantSlug, String email) {
        Instant now = clock.instant();
        purgeIfDue(now);
        String key = digest((clientIp == null ? "unknown" : clientIp) + '\0' + restaurantSlug + '\0' + email);
        Deque<Instant> recent = attempts.get(key);
        if (recent != null) {
            dropExpired(recent, now);
            if (recent.size() >= maxAttempts) {
                long retryAfter = Duration.between(now, recent.peekFirst().plus(window)).toSeconds() + 1;
                throw new TooManyRequestsException(MESSAGE, retryAfter);
            }
        } else {
            if (attempts.size() >= maxKeys && !makeRoom(now)) {
                throw new TooManyRequestsException(MESSAGE, window.toSeconds());
            }
            recent = new ArrayDeque<>(maxAttempts);
            attempts.put(key, recent);
        }
        recent.addLast(now);
    }

    private void purgeIfDue(Instant now) {
        if (Duration.between(lastPurge, now).compareTo(PURGE_INTERVAL) < 0) {
            return;
        }
        lastPurge = now;
        attempts.values().removeIf(recent -> {
            dropExpired(recent, now);
            return recent.isEmpty();
        });
    }

    /** Frees one slot by dropping a spent or least recently used key, or reports that every key is at its cap. */
    private boolean makeRoom(Instant now) {
        String oldestKey = null;
        Instant oldestAttempt = null;
        for (Map.Entry<String, Deque<Instant>> entry : attempts.entrySet()) {
            Deque<Instant> recent = entry.getValue();
            dropExpired(recent, now);
            if (recent.isEmpty()) {
                attempts.remove(entry.getKey());
                return true;
            }
            if (recent.size() >= maxAttempts) {
                continue;
            }
            Instant latest = recent.peekLast();
            if (oldestAttempt == null || latest.isBefore(oldestAttempt)) {
                oldestKey = entry.getKey();
                oldestAttempt = latest;
            }
        }
        if (oldestKey == null) {
            return false;
        }
        attempts.remove(oldestKey);
        return true;
    }

    private void dropExpired(Deque<Instant> recent, Instant now) {
        while (!recent.isEmpty() && !recent.peekFirst().plus(window).isAfter(now)) {
            recent.removeFirst();
        }
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
