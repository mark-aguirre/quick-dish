package ph.quickdish.api.payment.testing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.common.mail.CaptureEmailSender;
import ph.quickdish.api.common.mail.EmailMessage;

/**
 * Hands the local end-to-end suite the mail the capture sender kept, so a browser test can click a real
 * invitation link that a real template produced instead of asserting on log output or running a mail container.
 *
 * <p>It exists only under the {@code local-e2e} profile, never with {@code prod} or {@code production}, needs the
 * {@code X-E2E-Secret} header compared in constant time, and lives under {@code /api/test/**}, which Caddy never
 * routes. The capture sender it reads is itself impossible to load in production.
 */
@RestController
@RequestMapping("/api/test/v1/mail")
@Profile("local-e2e & !prod & !production")
public final class TestMailController {

    private static final Pattern LINK = Pattern.compile("https?://\\S*[?&]token=[A-Za-z0-9_-]{43}");

    private final CaptureEmailSender capture;
    private final byte[] expectedSecret;

    public TestMailController(CaptureEmailSender capture,
            @Value("${quickdish.e2e.server-secret:}") String serverSecret) {
        this.capture = capture;
        this.expectedSecret = serverSecret.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * @param to the recipient to read mail for
     * @return that recipient's captured messages, newest first
     */
    @GetMapping
    List<CapturedMail> forRecipient(@RequestParam String to, @RequestHeader("X-E2E-Secret") String secret) {
        requireSecret(secret);
        return capture.recent(to).stream().map(TestMailController::captured).toList();
    }

    /**
     * @param kind what the message was for
     * @param link the credential link in the body, so the suite does not have to parse the template itself
     */
    public record CapturedMail(String kind, String to, String subject, String textBody, String link) {
    }

    private static CapturedMail captured(EmailMessage message) {
        Matcher matcher = LINK.matcher(message.textBody());
        return new CapturedMail(message.kind().name(), message.to(), message.subject(), message.textBody(),
                matcher.find() ? matcher.group() : null);
    }

    private void requireSecret(String secret) {
        byte[] supplied = secret.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expectedSecret, supplied)) {
            throw new AccessDeniedException("Invalid E2E server secret");
        }
    }
}
