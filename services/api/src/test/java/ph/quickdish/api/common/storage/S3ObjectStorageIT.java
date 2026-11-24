package ph.quickdish.api.common.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * Checks the S3 adapter against a real S3-compatible server using only standard S3 calls, so a swap of the
 * server product (MinIO, RustFS, S3) cannot change the result.
 */
class S3ObjectStorageIT {
    private String bucket;
    private S3ObjectStorage storage;
    private S3Client inspector;

    @BeforeEach
    void connect() {
        bucket = "it-" + UUID.randomUUID().toString().substring(0, 8);
        inspector = TestObjectStore.client();
        storage = new S3ObjectStorage(TestObjectStore.properties(bucket));
    }

    @AfterEach
    void close() {
        storage.close();
        inspector.close();
    }

    @Test
    void createsTheBucketOnFirstUseAndStoresBytesWithTheirContentType() {
        storage.put("restaurants/a/products/one.png", "hello".getBytes(StandardCharsets.UTF_8), "image/png");

        assertThat(inspector.headBucket(HeadBucketRequest.builder().bucket(bucket).build())).isNotNull();
        assertThat(inspector.getObject(GetObjectRequest.builder().bucket(bucket).key("restaurants/a/products/one.png")
                .build(), ResponseTransformer.toBytes()).asUtf8String()).isEqualTo("hello");
        assertThat(inspector.headObject(HeadObjectRequest.builder().bucket(bucket)
                .key("restaurants/a/products/one.png").build()).contentType()).isEqualTo("image/png");
    }

    @Test
    void anExistingObjectIsReplacedAndDeleteRemovesIt() {
        storage.put("k/one.png", "first".getBytes(StandardCharsets.UTF_8), "image/png");
        storage.put("k/one.png", "second".getBytes(StandardCharsets.UTF_8), "image/png");
        assertThat(inspector.getObject(GetObjectRequest.builder().bucket(bucket).key("k/one.png").build(),
                ResponseTransformer.toBytes()).asUtf8String()).isEqualTo("second");

        storage.delete("k/one.png");

        assertThatThrownBy(() -> inspector.headObject(HeadObjectRequest.builder().bucket(bucket).key("k/one.png")
                .build())).isInstanceOfAny(NoSuchKeyException.class, S3Exception.class);
    }

    @Test
    void deletingAMissingObjectOrFromAMissingBucketIsANoOp() {
        assertThatCode(() -> storage.delete("never/existed.png")).doesNotThrowAnyException();
        storage.put("k/one.png", new byte[] {1}, "image/png");
        assertThatCode(() -> storage.delete("never/existed.png")).doesNotThrowAnyException();
        assertThatCode(() -> storage.delete("k/one.png")).doesNotThrowAnyException();
        assertThatCode(() -> storage.delete("k/one.png")).doesNotThrowAnyException();
    }

    @Test
    void anUnreachableServerSurfacesAsAnObjectStorageExceptionWithoutLeakingTheEndpoint() {
        S3ObjectStorage broken = new S3ObjectStorage(new StorageProperties(
                "http://127.0.0.1:1", "us-east-1", "nowhere", "access", "secret-value-123"));
        try {
            assertThatThrownBy(() -> broken.put("k/one.png", new byte[] {1}, "image/png"))
                    .isInstanceOf(ObjectStorageException.class)
                    .message().doesNotContain("127.0.0.1").doesNotContain("secret-value-123");
            assertThatThrownBy(() -> broken.delete("k/one.png")).isInstanceOf(ObjectStorageException.class);
        } finally {
            broken.close();
        }
    }

    @Test
    void opensAStoredObjectAsAStreamAndReportsAMissingObjectAsEmpty() throws Exception {
        byte[] content = "streamed-bytes".getBytes(StandardCharsets.UTF_8);
        storage.put("k/open.png", content, "image/png");

        try (java.io.InputStream stream = storage.open("k/open.png").orElseThrow()) {
            assertThat(stream.readAllBytes()).isEqualTo(content);
        }
        assertThat(storage.open("k/never-existed.png")).isEmpty();
    }

    @Test
    void opensNothingFromABucketThatWasNeverCreated() {
        assertThat(storage.open("k/one.png")).isEmpty();
    }

    @Test
    void anUnreachableServerSurfacesOpenFailuresAsAnObjectStorageException() {
        S3ObjectStorage broken = new S3ObjectStorage(new StorageProperties(
                "http://127.0.0.1:1", "us-east-1", "nowhere", "access", "secret-value-123"));
        try {
            assertThatThrownBy(() -> broken.open("k/one.png")).isInstanceOf(ObjectStorageException.class)
                    .message().doesNotContain("127.0.0.1").doesNotContain("secret-value-123");
        } finally {
            broken.close();
        }
    }}
