package ph.quickdish.api.reports;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;

/**
 * Where an export writes, opened only once the export has decided it will write.
 *
 * <p>The indirection exists so the response headers — the CSV content type and the attachment filename — are set
 * after the row-count check rather than before it. A refusal then leaves an untouched response for the problem
 * handler to write, instead of a {@code 409} wearing a {@code Content-Disposition} that promises a file.
 */
@FunctionalInterface
interface CsvSink {

    /** Commits the response's headers and hands back the body stream. */
    OutputStream openStream() throws IOException;

    /** The same, with the checked exception unwrapped, because a broken client connection is not a report's fault. */
    default OutputStream open() {
        try {
            return openStream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
