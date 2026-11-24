package ph.quickdish.api.catalog;

import java.util.Objects;

/**
 * An uploaded file is not an acceptable image. The message is fixed text for the caller and never repeats any
 * of the uploaded bytes.
 */
final class InvalidImageException extends RuntimeException {

    enum Reason {
        /** Not JPEG, PNG or WebP according to the file's own leading bytes. */
        UNSUPPORTED_FORMAT("The file is not a JPEG, PNG or WebP image."),
        /** The container is truncated or its structure or checksums do not hold together. */
        MALFORMED("The image file is damaged or incomplete."),
        /** Bytes follow the end of the image, the usual shape of a polyglot file. */
        TRAILING_DATA("The image file contains extra data after the image."),
        /** Embedded metadata looks like a script, markup or an executable. */
        SUSPICIOUS_CONTENT("The image file contains embedded code or markup."),
        /** The pixel dimensions are zero or larger than allowed. */
        DIMENSIONS("The image dimensions are not allowed.");

        private final String message;

        Reason(String message) {
            this.message = message;
        }
    }

    private final Reason reason;

    InvalidImageException(Reason reason) {
        super(Objects.requireNonNull(reason, "reason").message);
        this.reason = reason;
    }

    Reason reason() {
        return reason;
    }
}
