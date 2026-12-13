package ph.quickdish.api.tenant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/**
 * What a restaurant administrator may send. Shape and bounds are checked here by bean validation; the rules that
 * span rows (at most two windows a day, no overlap, the payment methods the PayMongo setup supports, the logo
 * belonging to this restaurant) are checked by {@link RestaurantSettingsService}, which sees the whole document.
 */
public final class RestaurantSettingsRequests {

    private RestaurantSettingsRequests() {
    }

    /**
     * A whole-document replace of the editable settings. The accepting-orders switch is deliberately absent: it has
     * its own pause and resume operations, so saving a stale form cannot resume ordering someone else paused.
     *
     * @param name the display name diners see
     * @param logoImageId an image this restaurant uploaded, or null to clear the logo
     * @param openingHours every published window; an empty list publishes none
     * @param paymentMethods the methods to offer at checkout, or null to follow the PayMongo setup
     */
    public record SettingsRequest(
            @NotBlank @Size(max = 120) String name,
            UUID logoImageId,
            @NotNull @Size(max = OpeningHours.MAX_WINDOWS) List<@Valid OpeningHourRequest> openingHours,
            @Size(min = 1, max = 4) List<@NotBlank String> paymentMethods) {
    }

    /**
     * One opening window in local Asia/Manila clock time.
     *
     * @param dayOfWeek ISO-8601 day of the week, 1 is Monday
     * @param opensAt {@code HH:MM} from 00:00 to 23:59
     * @param closesAt {@code HH:MM}, or {@code 24:00} for midnight at the end of the day
     */
    public record OpeningHourRequest(
            @NotNull @Min(1) @Max(7) Integer dayOfWeek,
            @NotBlank @Pattern(regexp = "^(2[0-3]|[01][0-9]):[0-5][0-9]$",
                    message = "must be HH:MM between 00:00 and 23:59") String opensAt,
            @NotBlank @Pattern(regexp = "^((2[0-3]|[01][0-9]):[0-5][0-9]|24:00)$",
                    message = "must be HH:MM between 00:00 and 24:00") String closesAt) {
    }

    /** @param note the message diners see instead of the default one; blank is treated as none */
    public record PauseRequest(@Size(max = Restaurant.PAUSE_NOTE_MAX) String note) {
    }
}
