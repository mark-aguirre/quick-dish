package ph.quickdish.api.catalog;

import java.time.LocalDate;
import java.time.ZoneId;

/** Calendar boundary shared by daily catalog features. */
final class CatalogTime {
    static final ZoneId MANILA = ZoneId.of("Asia/Manila");

    private CatalogTime() {
    }

    static LocalDate today() {
        return LocalDate.now(MANILA);
    }
}
