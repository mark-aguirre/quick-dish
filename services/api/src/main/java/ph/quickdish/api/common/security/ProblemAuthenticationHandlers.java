package ph.quickdish.api.common.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.web.util.UrlPathHelper;
import ph.quickdish.api.common.web.ApiProblemHandler;

/**
 * Writes the 401 and 403 produced inside the Spring Security filter chain as RFC 9457
 * {@code application/problem+json}, the same shape {@link ApiProblemHandler} produces for errors raised
 * by controllers. The chain runs before Spring MVC, so these failures never reach the MVC catch-all
 * handler (which would turn them into 500s). The presented credential is never echoed or logged.
 */
final class ProblemAuthenticationHandlers implements AuthenticationEntryPoint, AccessDeniedHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ProblemAuthenticationHandlers.class);
    private static final Pattern SAFE_PATH = Pattern.compile("/[A-Za-z0-9/_.-]{0,200}");
    private static final String UNAUTHORIZED_DETAIL = "A valid access token is required.";
    private static final String FORBIDDEN_DETAIL = "You do not have permission to do this.";

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        boolean tokenPresented = request.getHeader("Authorization") != null;
        response.setHeader("WWW-Authenticate", tokenPresented && exception instanceof OAuth2AuthenticationException
                ? "Bearer error=\"invalid_token\"" : "Bearer");
        LOG.debug("Unauthenticated request method={} cause={}", request.getMethod(),
                exception.getClass().getSimpleName());
        write(request, response, HttpServletResponse.SC_UNAUTHORIZED, "unauthorized", "Unauthorized",
                UNAUTHORIZED_DETAIL);
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException exception)
            throws IOException {
        LOG.debug("Forbidden request method={}", request.getMethod());
        write(request, response, HttpServletResponse.SC_FORBIDDEN, "forbidden", "Forbidden", FORBIDDEN_DETAIL);
    }

    private static void write(HttpServletRequest request, HttpServletResponse response, int status, String slug,
            String title, String detail) throws IOException {
        String requestId = ApiProblemHandler.safeRequestId(request.getHeader(ApiProblemHandler.REQUEST_ID_HEADER));
        response.setStatus(status);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader(ApiProblemHandler.REQUEST_ID_HEADER, requestId);
        response.setContentType("application/problem+json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(("{\"type\":\"urn:quickdish:problem:%s\",\"title\":\"%s\",\"status\":%d,"
                + "\"detail\":\"%s\",\"instance\":\"%s\",\"requestId\":\"%s\"}")
                .formatted(slug, title, status, detail, safePath(request), requestId));
    }

    private static String safePath(HttpServletRequest request) {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        return SAFE_PATH.matcher(path).matches() ? path : "/";
    }
}
