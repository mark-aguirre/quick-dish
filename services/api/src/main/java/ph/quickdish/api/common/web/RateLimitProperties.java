package ph.quickdish.api.common.web;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Request-rate budgets of the API ({@code quickdish.rate-limit.*}). Every value has a safe default and is validated
 * at start-up, so a bad value stops the boot instead of silently removing a limit or locking everyone out.
 *
 * <p>One budget is kept per category and per client key (see {@code RateLimitFilter}), so the categories never
 * compete: a flood of anonymous public reads cannot spend the staff console's allowance. {@code /actuator},
 * {@code /api/internal}, {@code /api/webhooks} and {@code /api/test} are not limited at all; they are operator,
 * provider and fixture traffic whose volume is not controlled by a client.
 *
 * @param enabled whether the filter runs at all. Only an operator shedding a known-bad limit should turn it off
 * @param maxKeysPerCategory the most client keys one category tracks, which bounds the memory the limiter can use;
 *        beyond it a request is admitted untracked rather than refused, so the limiter never becomes the outage
 * @param publicRead diner reads of a table menu and its images ({@code GET}/{@code HEAD} on {@code /api/public})
 * @param publicWrite diner writes: quote, checkout and starting a payment ({@code /api/public}, other methods)
 * @param auth staff sign-in, sign-up, refresh and sign-out ({@code /api/staff/v1/auth})
 * @param staff an authenticated staff, kitchen or admin request, keyed per restaurant and staff member
 * @param other everything else, including an unauthenticated request to a staff path
 */
@ConfigurationProperties("quickdish.rate-limit")
public record RateLimitProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("10000") int maxKeysPerCategory,
        Rule publicRead,
        Rule publicWrite,
        Rule auth,
        Rule staff,
        Rule other) {

    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final Duration MIN_WINDOW = Duration.ofSeconds(1);
    private static final Duration MAX_WINDOW = Duration.ofHours(1);
    private static final int MIN_LIMIT = 1;
    private static final int MAX_LIMIT = 1_000_000;
    private static final int MIN_KEYS = 100;
    private static final int MAX_KEYS = 1_000_000;

    public RateLimitProperties {
        if (maxKeysPerCategory < MIN_KEYS || maxKeysPerCategory > MAX_KEYS) {
            throw new IllegalArgumentException(
                    "quickdish.rate-limit.max-keys-per-category must be " + MIN_KEYS + "-" + MAX_KEYS);
        }
        publicRead = validated(publicRead, 600, "public-read");
        publicWrite = validated(publicWrite, 300, "public-write");
        auth = validated(auth, 20, "auth");
        staff = validated(staff, 300, "staff");
        other = validated(other, 60, "other");
    }

    /**
     * One category's budget: {@code limit} requests per {@code window}. The window is also the burst size, because a
     * bucket that has been idle for a whole window is back at {@code limit} tokens.
     *
     * <p>{@code limit} has no default of its own on purpose. A block that names only the window would otherwise be
     * bound with that shared default and silently tighten the category it belongs to; left null it is filled in by
     * {@link #validated} with the category's own documented default instead.
     *
     * @param limit requests per window, or null to take the category's own default
     * @param window the period the limit applies to, 1m unless the block names another
     */
    public record Rule(Integer limit, @DefaultValue("1m") Duration window) {
    }

    /**
     * Applies the category's own default to an absent block and to a block that does not name a limit, then
     * validates the result naming the full property.
     */
    private static Rule validated(Rule rule, int defaultLimit, String category) {
        Rule effective = rule == null
                ? new Rule(defaultLimit, MINUTE)
                : new Rule(rule.limit() == null ? defaultLimit : rule.limit(), rule.window());
        String property = "quickdish.rate-limit." + category;
        if (effective.limit() < MIN_LIMIT || effective.limit() > MAX_LIMIT) {
            throw new IllegalArgumentException(property + ".limit must be " + MIN_LIMIT + "-" + MAX_LIMIT);
        }
        Duration window = effective.window();
        if (window == null || window.compareTo(MIN_WINDOW) < 0 || window.compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException(property + ".window must be between 1 second and 1 hour");
        }
        return effective;
    }
}
