package ph.quickdish.api.diningtable;

/** Public-safe context returned when a valid chair QR is temporarily disabled. */
public record PublicOrderingUnavailableView(String tableLabel, String chairLabel, String message) {

    static PublicOrderingUnavailableView of(TableResolution resolution) {
        return new PublicOrderingUnavailableView(resolution.tableLabel(), resolution.chairLabel(),
                "Ordering is unavailable for %s · %s. Please ask a staff member for assistance."
                        .formatted(resolution.tableLabel(), resolution.chairLabel()));
    }
}
