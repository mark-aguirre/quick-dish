package ph.quickdish.api.common.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Writes the one {@code 429} body the API uses, for the filters that refuse a request before any controller or
 * exception handler can run. The shape matches {@code ApiProblemHandler}'s RFC 9457 output, so a client parses every
 * refusal the same way, and the detail is fixed text that reveals nothing about which keys, tokens or tenants exist.
 *
 * <p>{@code Retry-After} tells a well-behaved client when to come back. The {@code RateLimit-*} headers (the IETF
 * rate-limit header fields) are added only when the caller knows the budget it enforced; the failure-based limiters
 * publish no budget, because stating it would tell an attacker how many guesses are left.
 */
final class TooManyRequestsResponse {
    private static final Pattern SAFE_PATH = Pattern.compile("/[A-Za-z0-9/_.-]{0,200}");

    private TooManyRequestsResponse() {
    }

    /**
     * @param retryAfterSeconds whole seconds the client must wait, at least one
     * @param detail fixed, client-safe text; never a key, address, path or token
     * @param limit the budget that was exceeded, or null to publish no budget
     */
    static void write(HttpServletRequest request, HttpServletResponse response, long retryAfterSeconds,
            String detail, Integer limit) throws IOException {
        String requestId = ApiProblemHandler.safeRequestId(request.getHeader(ApiProblemHandler.REQUEST_ID_HEADER));
        String uri = request.getRequestURI();
        response.setStatus(429);
        response.setHeader("Retry-After", Long.toString(retryAfterSeconds));
        response.setHeader("Cache-Control", "no-store");
        response.setHeader(ApiProblemHandler.REQUEST_ID_HEADER, requestId);
        if (limit != null) {
            response.setHeader("RateLimit-Limit", Integer.toString(limit));
            response.setHeader("RateLimit-Remaining", "0");
            response.setHeader("RateLimit-Reset", Long.toString(retryAfterSeconds));
        }
        response.setContentType("application/problem+json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(("{\"type\":\"urn:quickdish:problem:too-many-requests\","
                + "\"title\":\"Too Many Requests\",\"status\":429,\"detail\":\"%s\",\"instance\":\"%s\","
                + "\"requestId\":\"%s\"}").formatted(detail, safePath(uri), requestId));
    }

    private static String safePath(String uri) {
        return uri != null && SAFE_PATH.matcher(uri).matches() ? uri : "/";
    }
}
