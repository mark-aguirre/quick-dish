package ph.quickdish.api.common.mail;

import jakarta.mail.internet.InternetAddress;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.http.HttpClient;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends through Resend's HTTP API ({@code POST /emails}) with the deployment's own API key as a bearer token.
 *
 * <p>The message is the same one {@link SmtpEmailSender} builds: one recipient, the configured sender address and
 * display name, the optional reply address, and both bodies, so Resend assembles the same
 * {@code multipart/alternative} every mail client can show the link from. The API is reached with the same
 * {@link RestClient} approach the payment gateway uses — the connect and read timeouts come from
 * {@code quickdish.mail.*}, and redirects are never followed, so the API key cannot be forwarded to another host.
 * {@code quickdish.mail.write-timeout} is an SMTP setting and is not read here.
 *
 * <p>Every request carries a {@code User-Agent}: Resend answers one without it with {@code 403}, however good the
 * key is, which would otherwise look like a credential problem only in a real deployment.
 *
 * <p>Any failure, refusal or timeout becomes an {@link EmailDeliveryException} whose message names the kind, the
 * masked recipient and, for a refusal, the status and Resend's own error code. Of a refusal's body nothing but
 * that code is read: the human message beside it quotes the recipient's address back ("you can only send testing
 * emails to your own email address"), so it must never reach a log line, and neither must the key. One
 * {@code WARN} carries the status and code, because {@link EmailDispatcher} logs the failure without the
 * exception's message and an operator has to be able to tell a bad key from an unverified domain. The dispatcher
 * runs after the transaction committed, so a failure here never fails an API call.
 */
@Component
@ConditionalOnProperty(name = "quickdish.mail.sender", havingValue = EmailProperties.RESEND)
class ResendEmailSender implements EmailSender {

    private static final Logger LOG = LoggerFactory.getLogger(ResendEmailSender.class);
    private static final String EMAILS_PATH = "/emails";
    /** Resend rejects a request without a {@code User-Agent} header with 403, whatever the key says. */
    private static final String USER_AGENT = "quickdish-api";
    private static final int MAX_ERROR_BYTES = 8 * 1024;
    /** The shape of a provider error code, so nothing else from the body can reach a log line. */
    private static final Pattern ERROR_CODE = Pattern.compile("[a-z0-9_-]{1,40}");
    private static final String UNKNOWN_ERROR = "unknown";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final EmailProperties properties;
    private final RestClient client;
    private final String authorization;
    private final String from;

    ResendEmailSender(EmailProperties properties) {
        this.properties = properties;
        this.authorization = "Bearer " + properties.resendApiKey();
        this.from = fromHeader(properties);
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.readTimeout());
        this.client = RestClient.builder()
                .baseUrl(properties.resendBaseUrl())
                .requestFactory(factory)
                .build();
    }

    @Override
    public void send(EmailMessage message) {
        Answer answer;
        try {
            answer = client.post()
                    .uri(EMAILS_PATH)
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .header(HttpHeaders.USER_AGENT, USER_AGENT)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(body(message))
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        boolean refused = status < 200 || status >= 300;
                        return new Answer(status, refused ? errorCode(response.getBody()) : null);
                    });
        } catch (RestClientException e) {
            throw new EmailDeliveryException("Resend delivery failed kind=%s to=%s"
                    .formatted(message.kind(), message.maskedRecipient()), e);
        }
        if (answer.status() < 200 || answer.status() >= 300) {
            String code = answer.errorCode() == null ? UNKNOWN_ERROR : answer.errorCode();
            LOG.warn("Resend refused a message kind={} to={} status={} error={}", message.kind(),
                    message.maskedRecipient(), answer.status(), code);
            throw new EmailDeliveryException("Resend delivery failed kind=%s to=%s status=%d error=%s"
                    .formatted(message.kind(), message.maskedRecipient(), answer.status(), code));
        }
    }

    /** What Resend answered: its status, and for a refusal its own error code and nothing else of the body. */
    private record Answer(int status, String errorCode) {
    }

    /**
     * Resend's own name for the failure ({@code validation_error}, {@code rate_limit_exceeded}, and so on), which
     * is what tells an operator a key is wrong from a domain that is not verified. Only a value shaped like a code
     * is accepted, and the message beside it is never read: it quotes the recipient's address.
     */
    private static String errorCode(InputStream stream) {
        try (InputStream body = stream) {
            JsonNode root = JSON.readTree(body.readNBytes(MAX_ERROR_BYTES));
            JsonNode named = root.path("name").isString() ? root.path("name") : root.path("type");
            if (!named.isString()) {
                return UNKNOWN_ERROR;
            }
            String code = named.asString().strip().toLowerCase(Locale.ROOT);
            return ERROR_CODE.matcher(code).matches() ? code : UNKNOWN_ERROR;
        } catch (IOException | JacksonException e) {
            return UNKNOWN_ERROR;
        }
    }

    /** The documented request body. One recipient, both bodies, and a reply address only when one is set. */
    private byte[] body(EmailMessage message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("from", from);
        payload.put("to", List.of(message.to()));
        payload.put("subject", message.subject());
        payload.put("text", message.textBody());
        payload.put("html", message.htmlBody());
        if (properties.replyTo() != null) {
            payload.put("reply_to", properties.replyTo());
        }
        return JSON.writeValueAsBytes(payload);
    }

    /**
     * The sender as one header value, {@code Display Name <address>}, quoted where the name needs it. The display
     * name is validated for control characters when the properties bind, so it cannot inject a second header.
     */
    private static String fromHeader(EmailProperties properties) {
        try {
            return new InternetAddress(properties.effectiveFrom(), properties.fromName(), "UTF-8")
                    .toUnicodeString();
        } catch (UnsupportedEncodingException e) {
            // UTF-8 is always available; a deployment must not start if it somehow is not.
            throw new IllegalStateException("quickdish.mail.from-name could not be encoded as UTF-8", e);
        }
    }
}
