package ph.quickdish.api.common.observability;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.pattern.CompositeConverter;
import java.util.regex.Pattern;

/** Redacts credential-shaped and tenant-identifying values before production messages are encoded. */
public final class SensitiveLogValueConverter extends CompositeConverter<ILoggingEvent> {
    private static final String REDACTED = "[REDACTED]";
    private static final Pattern UUID = Pattern.compile(
            "(?i)\\b[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\\b");
    private static final Pattern LABELED_VALUE = Pattern.compile(
            "(?i)(\\b(?:restaurantId|tenantId|credential|authorization|accessToken|refreshToken|token|secret|password|providerBody|providerPayload|payload|scene|sceneToken|e2eSecret)=)(?:\\\"[^\\\"]*\\\"|'[^']*'|\\S+)");
    private static final Pattern PAYMENT_SECRET = Pattern.compile(
            "(?i)\\b(?:sk_(?:test|live)|whsec_)[A-Za-z0-9_:-]+\\b");
    private static final Pattern JWT = Pattern.compile(
            "\\beyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\b");

    @Override
    protected String transform(ILoggingEvent event, String message) {
        String redacted = UUID.matcher(message).replaceAll(REDACTED);
        redacted = LABELED_VALUE.matcher(redacted).replaceAll("$1" + REDACTED);
        redacted = PAYMENT_SECRET.matcher(redacted).replaceAll(REDACTED);
        redacted = JWT.matcher(redacted).replaceAll(REDACTED);
        return redacted.replace('\r', '_').replace('\n', '_').replace('"', '_').replace('\\', '_');
    }
}
