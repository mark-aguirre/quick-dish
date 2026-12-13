package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.tenant.TenantId;

/** The usability predicate and the issuing rules of one credential link, with no database. */
class StaffCredentialTokenTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final UUID USER = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2027-03-14T09:00:00Z");
    private static final Duration HOUR = Duration.ofHours(1);

    @Test
    void theTtlIsAppliedFromTheSuppliedNowAndTheDigestIsCopied() {
        byte[] digest = digest((byte) 7);

        StaffCredentialToken token = issue(digest, HOUR);
        digest[0] = (byte) 0xFF;

        assertThat(token.getExpiresAt()).isEqualTo(NOW.plus(HOUR));
        assertThat(token.getUserId()).isEqualTo(USER);
        assertThat(token.getPurpose()).isEqualTo(StaffCredentialPurpose.INVITE);
        assertThat(token.tenantId()).isEqualTo(TENANT);
        assertThat(token.isUsable(NOW)).as("a caller's array cannot change a stored digest").isTrue();
    }

    @Test
    void aFreshLinkIsUsableUntilTheSecondItExpires() {
        StaffCredentialToken token = issue(digest((byte) 1), HOUR);

        assertThat(token.isUsable(NOW)).isTrue();
        assertThat(token.isUsable(NOW.plus(HOUR).minusSeconds(1))).as("one second before").isTrue();
        assertThat(token.isUsable(NOW.plus(HOUR))).as("at the expiry").isFalse();
        assertThat(token.isUsable(NOW.plus(HOUR).plusSeconds(1))).as("after the expiry").isFalse();
    }

    @Test
    void aConsumedLinkIsNeverUsableAgain() {
        StaffCredentialToken token = issue(digest((byte) 2), HOUR);

        token.markConsumed(NOW.plusSeconds(10));

        assertThat(token.isUsable(NOW.plusSeconds(11))).isFalse();
        assertThat(token.isUsable(NOW)).as("not even earlier in the window").isFalse();
    }

    @Test
    void aRevokedLinkIsNeverUsableAgain() {
        StaffCredentialToken token = issue(digest((byte) 3), HOUR);

        token.markRevoked(NOW.plusSeconds(10));

        assertThat(token.isUsable(NOW.plusSeconds(11))).isFalse();
        assertThat(token.isUsable(NOW)).isFalse();
    }

    @Test
    void onlyA32ByteDigestIsAccepted() {
        for (int length : new int[] {0, 16, 31, 33, 64}) {
            byte[] wrong = new byte[length];
            assertThatThrownBy(() -> issue(wrong, HOUR))
                    .as("length %d", length)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("SHA-256");
        }
        assertThatThrownBy(() -> issue(null, HOUR)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void aLinkMustExpireAfterItIsCreated() {
        assertThatThrownBy(() -> issue(digest((byte) 4), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> issue(digest((byte) 4), Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> issue(digest((byte) 4), null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void aTenantAUserAPurposeAndATimeAreAllRequired() {
        byte[] digest = digest((byte) 5);
        assertThatThrownBy(() -> StaffCredentialToken.issue(null, USER, StaffCredentialPurpose.INVITE, digest,
                ADMIN, NOW, HOUR)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> StaffCredentialToken.issue(TENANT, null, StaffCredentialPurpose.INVITE, digest,
                ADMIN, NOW, HOUR)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> StaffCredentialToken.issue(TENANT, USER, null, digest, ADMIN, NOW, HOUR))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> StaffCredentialToken.issue(TENANT, USER, StaffCredentialPurpose.INVITE, digest,
                ADMIN, null, HOUR)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void aSelfServiceResetHasNoIssuingAdministrator() {
        StaffCredentialToken token = StaffCredentialToken.issue(TENANT, USER,
                StaffCredentialPurpose.PASSWORD_RESET, digest((byte) 6), null, NOW, HOUR);

        assertThat(token.getPurpose()).isEqualTo(StaffCredentialPurpose.PASSWORD_RESET);
        assertThat(token.isUsable(NOW)).isTrue();
    }

    @Test
    void onlyOurOwnTokenShapeReachesTheDatabase() {
        assertThat(StaffCredentialTokens.wellFormed("A".repeat(43))).isTrue();
        assertThat(StaffCredentialTokens.wellFormed("-_".repeat(21) + "a")).isTrue();
        assertThat(StaffCredentialTokens.wellFormed(null)).isFalse();
        assertThat(StaffCredentialTokens.wellFormed("")).isFalse();
        assertThat(StaffCredentialTokens.wellFormed("A".repeat(42))).isFalse();
        assertThat(StaffCredentialTokens.wellFormed("A".repeat(44))).isFalse();
        assertThat(StaffCredentialTokens.wellFormed("A".repeat(42) + "=")).isFalse();
        assertThat(StaffCredentialTokens.wellFormed("A".repeat(42) + "/")).isFalse();
        assertThat(StaffCredentialTokens.digest("A".repeat(43))).hasSize(32);
        assertThat(StaffCredentialTokens.digest("A".repeat(43)))
                .isEqualTo(StaffCredentialTokens.digest("A".repeat(43)));
        assertThat(StaffCredentialTokens.digest("A".repeat(43)))
                .isNotEqualTo(StaffCredentialTokens.digest("B".repeat(43)));
    }

    private static StaffCredentialToken issue(byte[] digest, Duration lifetime) {
        return StaffCredentialToken.issue(TENANT, USER, StaffCredentialPurpose.INVITE, digest, ADMIN, NOW,
                lifetime);
    }

    private static byte[] digest(byte marker) {
        byte[] digest = new byte[32];
        Arrays.fill(digest, marker);
        return digest;
    }
}
