package ph.quickdish.api.common.security;

import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * The single password hasher for staff accounts. Hashes are Argon2id with explicit parameters
 * (OWASP minimum: 19 MiB memory, 2 iterations, 1 lane) and carry an {@code {argon2id}} prefix, so
 * parameters or algorithms can change later while old hashes keep verifying.
 */
@Configuration(proxyBeanMethods = false)
public class PasswordEncoderConfiguration {

    static final String ARGON2ID = "argon2id";
    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;
    private static final int PARALLELISM = 1;
    private static final int MEMORY_KIB = 19_456;
    private static final int ITERATIONS = 2;

    @Bean
    PasswordEncoder passwordEncoder() {
        PasswordEncoder argon2id = new Argon2PasswordEncoder(SALT_BYTES, HASH_BYTES, PARALLELISM, MEMORY_KIB, ITERATIONS);
        return new DelegatingPasswordEncoder(ARGON2ID, Map.of(ARGON2ID, argon2id));
    }
}