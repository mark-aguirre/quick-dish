package ph.quickdish.api.tenant;

/**
 * Which stored PayMongo credential set a payment belongs to. {@link #TEST} and {@link #LIVE} are stored and used
 * independently; {@link #NONE} is money that reached no provider at all, which is cash taken at the counter.
 *
 * <p>{@code NONE} is never a deployment's active environment: {@code PaymentProperties.environment()} names the
 * credential set this deployment calls PayMongo with, and that is {@code TEST} or {@code LIVE} and nothing else.
 * Cash belongs to no credential set, which is why it is its own value rather than whichever of the two happened to
 * be configured: a deployment that switches between them must not make yesterday's cash disappear from a report.
 */
public enum PaymentEnvironment {
    TEST("sk_test_"),
    LIVE("sk_live_"),
    /** Cash in the drawer: no credentials, no session, no provider. */
    NONE(null);

    private final String secretKeyPrefix;

    PaymentEnvironment(String secretKeyPrefix) {
        this.secretKeyPrefix = secretKeyPrefix;
    }

    /** The prefix a PayMongo secret key for this environment must start with, or null for {@link #NONE}. */
    public String secretKeyPrefix() {
        return secretKeyPrefix;
    }

    /**
     * Parses the exact names {@code TEST}, {@code LIVE} and {@code NONE}.
     *
     * @throws IllegalArgumentException for anything else
     */
    public static PaymentEnvironment parse(String value) {
        for (PaymentEnvironment environment : values()) {
            if (environment.name().equals(value)) {
                return environment;
            }
        }
        throw new IllegalArgumentException("Environment must be TEST, LIVE or NONE");
    }
}
