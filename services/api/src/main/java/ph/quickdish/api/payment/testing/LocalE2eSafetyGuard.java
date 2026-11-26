package ph.quickdish.api.payment.testing;

import java.util.Arrays;
import java.util.Set;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Fails startup before any test seam can coexist with a production profile. */
@Component
public final class LocalE2eSafetyGuard {
    public LocalE2eSafetyGuard(Environment environment) {
        validate(environment.getActiveProfiles());
    }

    public static void validate(String[] profiles) {
        Set<String> active = Set.copyOf(Arrays.asList(profiles));
        if (active.contains("local-e2e") && (active.contains("prod") || active.contains("production"))) {
            throw new IllegalStateException("The local-e2e profile cannot run with prod or production");
        }
    }
}
