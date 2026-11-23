package ph.quickdish.api.tenant;

/** PayMongo mode a credential set belongs to. TEST and LIVE are stored and used independently. */
public enum PaymentEnvironment {
    TEST("sk_test_"),
    LIVE("sk_live_");

    private final String secretKeyPrefix;

    PaymentEnvironment(String secretKeyPrefix) {
        this.secretKeyPrefix = secretKeyPrefix;
    }

    /** The prefix a PayMongo secret key for this environment must start with. */
    public String secretKeyPrefix() {
        return secretKeyPrefix;
    }

    /**
     * Parses the exact names {@code TEST} and {@code LIVE}.
     *
     * @throws IllegalArgumentException for anything else
     */
    public static PaymentEnvironment parse(String value) {
        for (PaymentEnvironment environment : values()) {
            if (environment.name().equals(value)) {
                return environment;
            }
        }
        throw new IllegalArgumentException("Environment must be TEST or LIVE");
    }
}