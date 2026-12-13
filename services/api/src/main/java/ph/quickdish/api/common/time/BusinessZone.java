package ph.quickdish.api.common.time;

import java.time.ZoneId;

/**
 * The one business time zone QuickDish works in. Restaurants, diners and staff are all in the Philippines, so a
 * date or a clock time shown to a person is always this zone; instants are still stored and compared as UTC.
 */
public final class BusinessZone {

    /** Asia/Manila. */
    public static final ZoneId ID = ZoneId.of("Asia/Manila");

    /** The IANA name, for a response field or a mail body. */
    public static final String NAME = "Asia/Manila";

    private BusinessZone() {
    }
}
