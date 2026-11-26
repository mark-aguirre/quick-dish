package ph.quickdish.api.common.storage;

import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * {@link ObjectStorage} over the standard S3 API (path-style addressing, static credentials), so it works with
 * MinIO, RustFS and AWS S3 alike. It sticks to PutObject, GetObject, DeleteObject, HeadBucket and CreateBucket, and turns off
 * the SDK's default integrity-checksum trailers, which some S3-compatible servers do not implement.
 */
public final class S3ObjectStorage implements ObjectStorage, AutoCloseable {
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration ATTEMPT_TIMEOUT = Duration.ofSeconds(10);
    private static final int NOT_FOUND = 404;
    private static final int CONFLICT = 409;

    private final S3Client client;
    private final String bucket;
    private volatile boolean bucketReady;

    public S3ObjectStorage(StorageProperties properties) {
        this.bucket = properties.bucket();
        this.client = S3Client.builder()
                .endpointOverride(URI.create(properties.endpoint().strip()))
                .region(Region.of(properties.region()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())))
                .forcePathStyle(true)
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .apiCallTimeout(CALL_TIMEOUT)
                        .apiCallAttemptTimeout(ATTEMPT_TIMEOUT)
                        .build())
                .build();
    }

    @Override
    public void put(String key, byte[] content, String contentType) {
        try {
            ensureBucket();
            client.putObject(PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .contentType(contentType)
                    .build(), RequestBody.fromBytes(content));
        } catch (SdkException e) {
            throw new ObjectStorageException("Could not store the object", e);
        }
    }

    @Override
    public Optional<InputStream> open(String key) {
        try {
            return Optional.of(client.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build()));
        } catch (S3Exception e) {
            if (e.statusCode() == NOT_FOUND) {
                return Optional.empty(); // no such key, or the bucket was never created
            }
            throw new ObjectStorageException("Could not read the object", e);
        } catch (SdkException e) {
            throw new ObjectStorageException("Could not read the object", e);
        }
    }

    @Override
    public void delete(String key) {
        try {
            client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
        } catch (S3Exception e) {
            if (e.statusCode() != NOT_FOUND) {
                throw new ObjectStorageException("Could not delete the object", e);
            }
            // The bucket does not exist, so the object cannot either.
        } catch (SdkException e) {
            throw new ObjectStorageException("Could not delete the object", e);
        }
    }

    @Override
    public void checkHealth() {
        try {
            ensureBucket();
            client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        } catch (SdkException e) {
            throw new ObjectStorageException("Could not check object storage health", e);
        }
    }

    /** Creates the bucket the first time it is needed; concurrent creators are tolerated. */
    private void ensureBucket() {
        if (bucketReady) {
            return;
        }
        try {
            client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        } catch (S3Exception e) {
            if (e.statusCode() != NOT_FOUND) {
                throw e;
            }
            try {
                client.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
            } catch (S3Exception created) {
                if (created.statusCode() != CONFLICT) {
                    throw created;
                }
            }
        }
        bucketReady = true;
    }

    @Override
    public void close() {
        client.close();
    }
}
