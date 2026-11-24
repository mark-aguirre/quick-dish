package ph.quickdish.api.common.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class StoragePropertiesTest {
    private static StorageProperties valid() {
        return new StorageProperties("http://minio:9000", "us-east-1", "quickdish-media", "access", "secret-value");
    }

    @Test
    void acceptsAnHttpEndpointAndABucketThatFollowsS3NamingRules() {
        assertThatCode(StoragePropertiesTest::valid).doesNotThrowAnyException();
        assertThatCode(() -> new StorageProperties("https://s3.example.com", "ap-southeast-1", "a.b-c1", "a", "s"))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "minio:9000", "ftp://minio:9000", "file:///etc", "http://", "not a url",
            "http://user:pass@minio:9000"})
    void rejectsAnEndpointThatIsNotAPlainHttpUrl(String endpoint) {
        assertThatThrownBy(() -> new StorageProperties(endpoint, "us-east-1", "quickdish-media", "a", "s"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"ab", "UPPER", "has_underscore", "-leading", "trailing-", "has space", "a..b",
            "../escape", "192.168.0.1"})
    void rejectsABucketNameS3WouldRefuse(String bucket) {
        assertThatThrownBy(() -> new StorageProperties("http://minio:9000", "us-east-1", bucket, "a", "s"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" "})
    void rejectsMissingCredentials(String blank) {
        assertThatThrownBy(() -> new StorageProperties("http://minio:9000", "us-east-1", "quickdish-media", blank, "s"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StorageProperties("http://minio:9000", "us-east-1", "quickdish-media", "a", blank))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void defaultsTheRegionAndNeverPrintsTheCredentials() {
        StorageProperties properties = new StorageProperties("http://minio:9000", null, "quickdish-media", "access-id",
                "secret-value");

        assertThat(properties.region()).isEqualTo("us-east-1");
        assertThat(properties.toString()).doesNotContain("secret-value").doesNotContain("access-id");
    }

    @Test
    void validationMessagesDoNotRepeatTheSecretValues() {
        assertThatThrownBy(() -> new StorageProperties("nonsense", "us-east-1", "quickdish-media", "access-id",
                "secret-value")).message().doesNotContain("secret-value").doesNotContain("access-id");
    }
}
