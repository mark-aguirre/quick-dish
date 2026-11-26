package ph.quickdish.api.catalog;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ProductImageMaintenanceIT {
    @Test
    void quotaChecksCountAndTotalBytes() {
        ProductImageQuota quota = new ProductImageQuota(2, 10);

        assertThatCode(() -> quota.requireCapacity(1, 5, 5)).doesNotThrowAnyException();
        assertThatThrownBy(() -> quota.requireCapacity(2, 5, 1)).isInstanceOf(ImageQuotaExceededException.class);
        assertThatThrownBy(() -> quota.requireCapacity(1, 9, 2)).isInstanceOf(ImageQuotaExceededException.class);
    }
}
