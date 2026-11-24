package ph.quickdish.api.catalog;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/**
 * An image ready to be sent to a customer: its stored content type, its size and a stream of its bytes. It carries
 * no object key. The holder owns the stream and must close it.
 */
public record PublicImage(String contentType, long sizeBytes, InputStream content) implements Closeable {

    public PublicImage {
        Objects.requireNonNull(contentType, "contentType");
        Objects.requireNonNull(content, "content");
    }

    @Override
    public void close() throws IOException {
        content.close();
    }
}
