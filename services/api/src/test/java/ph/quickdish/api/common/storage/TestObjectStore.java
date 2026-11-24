package ph.quickdish.api.common.storage;

import java.net.URI;
import java.time.Duration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

/**
 * One S3-compatible server (the same pinned image as the local compose service) shared by the tests of a
 * JVM. The application is configured only through the public S3 API, so nothing here is server specific.
 */
public final class TestObjectStore {
    public static final String ACCESS_KEY = "it-access-key";
    public static final String SECRET_KEY = "it-secret-key-0123456789";
    public static final String BUCKET = "quickdish-it";

    private static final String IMAGE =
            "rustfs/rustfs@sha256:ee717072290bec9b11abfc0365f8310b00df1cd9b3639943edae47bdef05044a";
    private static GenericContainer<?> container;

    private TestObjectStore() {
    }

    public static synchronized String endpoint() {
        if (container == null) {
            GenericContainer<?> started = new GenericContainer<>(DockerImageName.parse(IMAGE))
                    .withEnv("RUSTFS_ADDRESS", ":9000")
                    .withEnv("RUSTFS_ACCESS_KEY", ACCESS_KEY)
                    .withEnv("RUSTFS_SECRET_KEY", SECRET_KEY)
                    .withExposedPorts(9000)
                    .waitingFor(Wait.forHttp("/health").forPort(9000).withStartupTimeout(Duration.ofSeconds(90)));
            started.start();
            container = started;
        }
        return "http://%s:%d".formatted(container.getHost(), container.getMappedPort(9000));
    }

    public static void register(DynamicPropertyRegistry registry) {
        registry.add("quickdish.storage.endpoint", TestObjectStore::endpoint);
        registry.add("quickdish.storage.bucket", () -> BUCKET);
        registry.add("quickdish.storage.access-key", () -> ACCESS_KEY);
        registry.add("quickdish.storage.secret-key", () -> SECRET_KEY);
    }

    public static StorageProperties properties(String bucket) {
        return new StorageProperties(endpoint(), "us-east-1", bucket, ACCESS_KEY, SECRET_KEY);
    }

    /** An independent client, used by tests to inspect what the application really stored. */
    public static S3Client client() {
        return S3Client.builder()
                .endpointOverride(URI.create(endpoint()))
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS_KEY, SECRET_KEY)))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
    }
}
