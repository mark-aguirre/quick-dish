package ph.quickdish.api.kitchen;

import com.jayway.jsonpath.JsonPath;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Real HTTP requests against the running server, with a staff bearer token, for the staff-side tests. */
public final class StaffHttp {

    private final HttpClient http = HttpClient.newHttpClient();
    private final int port;

    public StaffHttp(int port) {
        this.port = port;
    }

    /** A complete response. */
    public record Response(int status, String body, HttpHeaders headers) {
        public <T> T json(String path) {
            return JsonPath.read(body, path);
        }

        public String header(String name) {
            return headers.firstValue(name).orElse("");
        }
    }

    public Response get(String path, String token) {
        return send("GET", path, token, null);
    }

    public Response post(String path, String token, String json) {
        return send("POST", path, token, json);
    }

    public Response send(String method, String path, String token, String json) {
        return send(method, path, token, json, Map.of());
    }

    /** The same request with extra headers, which is how a diner's own order token travels. */
    public Response send(String method, String path, String token, String json, Map<String, String> headers) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:%d%s".formatted(port, path)))
                .timeout(Duration.ofSeconds(30));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        headers.forEach(builder::header);
        if (json != null) {
            builder.header("Content-Type", "application/json");
        }
        builder.method(method, json == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        try {
            HttpResponse<byte[]> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            return new Response(response.statusCode(), new String(response.body(), StandardCharsets.UTF_8),
                    response.headers());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Opens a server-sent-event stream; the caller must close it. */
    public SseStream stream(String path, String token) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:%d%s".formatted(port, path)))
                .header("Accept", "text/event-stream");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        try {
            HttpResponse<InputStream> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            return new SseStream(response);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** One SSE frame: an event with its fields, or a block of comment lines (heartbeats). */
    public record Frame(String id, String event, String data, List<String> comments) {
        public <T> T json(String path) {
            return JsonPath.read(data, path);
        }
    }

    /** A live SSE response read on its own thread. Non-200 answers expose their whole body in {@link #body()}. */
    public static final class SseStream implements AutoCloseable {
        private final HttpResponse<InputStream> response;
        private final BlockingQueue<Frame> frames = new LinkedBlockingQueue<>();
        private final StringBuilder errorBody = new StringBuilder();
        private volatile boolean ended;
        private final Thread reader;

        SseStream(HttpResponse<InputStream> response) {
            this.response = response;
            this.reader = new Thread(this::read, "test-sse-reader");
            this.reader.setDaemon(true);
            this.reader.start();
        }

        public int status() {
            return response.statusCode();
        }

        public String header(String name) {
            return response.headers().firstValue(name).orElse("");
        }

        /** The whole body of a non-200 response; blocks until it has been read. */
        public String body() {
            try {
                reader.join(10_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return errorBody.toString();
        }

        public boolean ended() {
            return ended;
        }

        /** The next frame, or null when none arrives in time. */
        public Frame next(Duration wait) {
            try {
                return frames.poll(wait.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }

        /** The next event frame (comments skipped), or null. */
        public Frame nextEvent(Duration wait) {
            long deadline = System.nanoTime() + wait.toNanos();
            while (true) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    return null;
                }
                Frame frame = next(Duration.ofNanos(left));
                if (frame == null) {
                    return null;
                }
                if (frame.event() != null) {
                    return frame;
                }
            }
        }

        private void read() {
            try (BufferedReader lines = new BufferedReader(new InputStreamReader(response.body(),
                    StandardCharsets.UTF_8))) {
                if (response.statusCode() != 200) {
                    String line;
                    while ((line = lines.readLine()) != null) {
                        errorBody.append(line).append('\n');
                    }
                    return;
                }
                String id = null;
                String event = null;
                StringBuilder data = new StringBuilder();
                List<String> comments = new ArrayList<>();
                String line;
                while ((line = lines.readLine()) != null) {
                    if (line.isEmpty()) {
                        if (event != null || data.length() > 0 || !comments.isEmpty()) {
                            frames.add(new Frame(id, event, data.length() == 0 ? null : data.toString(),
                                    List.copyOf(comments)));
                        }
                        id = null;
                        event = null;
                        data.setLength(0);
                        comments.clear();
                    } else if (line.startsWith(":")) {
                        comments.add(line.substring(1).strip());
                    } else if (line.startsWith("id:")) {
                        id = line.substring(3).strip();
                    } else if (line.startsWith("event:")) {
                        event = line.substring(6).strip();
                    } else if (line.startsWith("data:")) {
                        data.append(line.substring(5).strip());
                    }
                }
            } catch (IOException e) {
                // closed by the test or by the server
            } finally {
                ended = true;
            }
        }

        @Override
        public void close() {
            try {
                response.body().close();
            } catch (IOException e) {
                // already closed
            }
        }
    }
}
