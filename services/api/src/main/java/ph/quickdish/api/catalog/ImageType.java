package ph.quickdish.api.catalog;

import java.util.Locale;
import java.util.Optional;

/** The image formats a product may use. The content type and extension are fixed here, never taken from a client. */
enum ImageType {
    JPEG("image/jpeg", "jpg"),
    PNG("image/png", "png"),
    WEBP("image/webp", "webp");

    private final String contentType;
    private final String extension;

    ImageType(String contentType, String extension) {
        this.contentType = contentType;
        this.extension = extension;
    }

    String contentType() {
        return contentType;
    }

    String extension() {
        return extension;
    }

    /** The format whose content type equals the given value exactly (case-insensitive, no parameters). */
    static Optional<ImageType> forContentType(String declared) {
        if (declared == null) {
            return Optional.empty();
        }
        String normalized = declared.strip().toLowerCase(Locale.ROOT);
        for (ImageType type : values()) {
            if (type.contentType.equals(normalized)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }
}
