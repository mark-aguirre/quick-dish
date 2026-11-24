package ph.quickdish.api.common.storage;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Connection settings for the S3-compatible object store ({@code quickdish.storage.*}). The values are validated
 * when the application starts, so a missing or malformed setting stops the boot instead of failing the first
 * upload. Messages name the property, never its value; {@link #toString()} hides the credentials.
 *
 * @param endpoint  http(s) URL of the S3 API, for example {@code http://minio:9000}
 * @param region    signing region; most S3-compatible servers accept any value
 * @param bucket    bucket for all media; created on first use when it does not exist
 * @param accessKey access key id
 * @param secretKey secret access key
 */
@ConfigurationProperties("quickdish.storage")
public record StorageProperties(String endpoint, String region, String bucket, String accessKey, String secretKey) {
    private static final String DEFAULT_REGION = "us-east-1";
    private static final Pattern BUCKET = Pattern.compile("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]");
    private static final Pattern IPV4_LIKE = Pattern.compile("\\d+\\.\\d+\\.\\d+\\.\\d+");

    public StorageProperties {
        if (!isHttpUrl(endpoint)) {
            throw new IllegalArgumentException("quickdish.storage.endpoint must be an http(s) URL without credentials");
        }
        if (region == null || region.isBlank()) {
            region = DEFAULT_REGION;
        }
        if (bucket == null || !BUCKET.matcher(bucket).matches() || bucket.contains("..")
                || IPV4_LIKE.matcher(bucket).matches()) {
            throw new IllegalArgumentException("quickdish.storage.bucket must be a valid S3 bucket name");
        }
        if (accessKey == null || accessKey.isBlank()) {
            throw new IllegalArgumentException("quickdish.storage.access-key is required");
        }
        if (secretKey == null || secretKey.isBlank()) {
            throw new IllegalArgumentException("quickdish.storage.secret-key is required");
        }
    }

    private static boolean isHttpUrl(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            URI uri = new URI(value.strip());
            return ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    @Override
    public String toString() {
        return "StorageProperties[endpoint=%s, region=%s, bucket=%s, accessKey=<redacted>, secretKey=<redacted>]"
                .formatted(endpoint, region, bucket);
    }
}
