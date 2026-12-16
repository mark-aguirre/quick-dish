package ph.quickdish.api.common.mail;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * The Resend adapter against a stubbed Resend: the exact request, the same message content the SMTP sender
 * produces, and what a failure is allowed to say.
 *
 * <p>Resend's own API is theirs and is not re-tested here. What is ours is the request (one recipient, the
 * configured sender and its display name, the optional reply address, both bodies), the bearer credential, and a
 * failure that surfaces as an {@link EmailDeliveryException} naming nothing but the kind, a masked address and the
 * status. The API key and the credential link in the body must appear in neither an exception nor a log line.
 */
@ExtendWith(OutputCaptureExtension.class)
class ResendEmailSenderTest {

    private static final String PATH = "/emails";
    private static final String API_KEY = "re_test_ApiKey_000000000000000000";
    private static final String TOKEN = "A".repeat(43);
    private static final String LINK = "https://app.quickdish.test/invite?code=casa-verde&token=" + TOKEN;
    private static final String SUBJECT = "Set up your QuickDish account for Casa Verde";
    private static final Duration TEN = Duration.ofSeconds(10);

    private WireMockServer provider;

    @BeforeEach
    void start() {
        provider = new WireMockServer(options().dynamicPort());
        provider.start();
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"4ef9a417-02e9-4d39-ad75-9611e0fcc33c\"}")));
    }

    @AfterEach
    void stop() {
        provider.stop();
    }

    private EmailProperties properties(String fromName, String replyTo, Duration readTimeout) {
        return new EmailProperties("resend", "staff@quickdish.test", fromName, replyTo, null, 587, null, null,
                true, false, API_KEY, "http://localhost:" + provider.port(), TEN, readTimeout, TEN);
    }

    private static EmailMessage message() {
        return new EmailMessage("ana@casa-verde.test", SUBJECT, "Hi Ana,\nSet your password here:\n" + LINK + "\n",
                "<p>Hi Ana,</p><p><a href=\"" + LINK.replace("&", "&amp;") + "\">Set your password</a></p>",
                EmailKind.STAFF_INVITE);
    }

    private LoggedRequest onlyRequest() {
        var requests = provider.findAll(postRequestedFor(urlEqualTo(PATH)));
        assertThat(requests).hasSize(1);
        return requests.getFirst();
    }

    @Test
    void sendsOneMessageToOneRecipientWithBothBodiesAndTheConfiguredSenderAndReplyAddress() {
        ResendEmailSender sender = new ResendEmailSender(
                properties("QuickDish Staff", "support@quickdish.test", TEN));
        EmailMessage original = message();

        sender.send(original);

        LoggedRequest request = onlyRequest();
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer " + API_KEY);
        assertThat(request.getHeader("Content-Type")).startsWith("application/json");
        // Resend answers a request without a User-Agent with 403, however good the key is.
        assertThat(request.getHeader("User-Agent")).isEqualTo("quickdish-api");
        provider.verify(postRequestedFor(urlEqualTo(PATH)).withRequestBody(equalToJson("""
                {"from":"QuickDish Staff <staff@quickdish.test>",
                 "to":["ana@casa-verde.test"],
                 "subject":"%s",
                 "text":%s,
                 "html":%s,
                 "reply_to":"support@quickdish.test"}
                """.formatted(SUBJECT, quoted(original.textBody()), quoted(original.htmlBody())))));
    }

    @Test
    void anOptionalReplyAddressIsLeftOutRatherThanSentEmpty() {
        ResendEmailSender sender = new ResendEmailSender(properties("QuickDish", null, TEN));

        sender.send(message());

        assertThat(onlyRequest().getBodyAsString()).doesNotContain("reply_to");
    }

    @Test
    void aDisplayNameIsQuotedAndANonAsciiOneTravelsAsUtf8() {
        ResendEmailSender sender = new ResendEmailSender(properties("QuickDish, Café Ñuñez", null, TEN));

        sender.send(message());

        assertThat(onlyRequest().getBodyAsString())
                .contains("\\\"QuickDish, Café Ñuñez\\\" <staff@quickdish.test>");
    }

    @Test
    void aRefusalIsReportedByStatusAndProviderErrorCodeAndNothingTheBodyEchoesBack(CapturedOutput output) {
        // The 403 an unverified account answers with quotes the recipient's own address back at us.
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(403)
                .withHeader("Content-Type", "application/json")
                .withBody("""
                        {"statusCode":403,"name":"validation_error",
                         "message":"You can only send testing emails to your own email address \
                        (ana@casa-verde.test)"}""")));
        ResendEmailSender sender = new ResendEmailSender(properties("QuickDish", null, TEN));

        assertThatThrownBy(() -> sender.send(message()))
                .isInstanceOf(EmailDeliveryException.class)
                .hasMessageContaining("STAFF_INVITE")
                .hasMessageContaining("a***@casa-verde.test")
                .hasMessageContaining("status=403")
                .hasMessageContaining("error=validation_error")
                .hasMessageNotContaining(TOKEN)
                .hasMessageNotContaining(API_KEY)
                .hasMessageNotContaining("ana@casa-verde.test")
                .hasMessageNotContaining("your own email address")
                .hasMessageNotContaining(SUBJECT);
        // The operator sees which failure it was, and still no key, link or address.
        assertThat(output).contains("status=403").contains("error=validation_error")
                .contains("a***@casa-verde.test")
                .doesNotContain(API_KEY).doesNotContain(TOKEN).doesNotContain("ana@casa-verde.test")
                .doesNotContain("your own email address").doesNotContain(SUBJECT);
    }

    @Test
    void aRefusalWithoutAReadableErrorCodeStillFailsWithItsStatus() {
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(500)
                .withHeader("Content-Type", "text/html")
                .withBody("<html>gateway trouble</html>")));
        ResendEmailSender sender = new ResendEmailSender(properties("QuickDish", null, TEN));

        assertThatThrownBy(() -> sender.send(message()))
                .isInstanceOf(EmailDeliveryException.class)
                .hasMessageContaining("status=500")
                .hasMessageContaining("error=unknown")
                .hasMessageNotContaining("gateway trouble");
    }

    @Test
    void aProviderThatCannotBeReachedOrAnswersTooLateBecomesADeliveryException() {
        provider.stubFor(post(urlEqualTo(PATH))
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        ResendEmailSender unreachable = new ResendEmailSender(properties("QuickDish", null, TEN));

        assertThatThrownBy(() -> unreachable.send(message()))
                .isInstanceOf(EmailDeliveryException.class)
                .hasMessageContaining("STAFF_INVITE")
                .hasMessageContaining("a***@casa-verde.test")
                .hasMessageNotContaining(TOKEN)
                .hasMessageNotContaining(API_KEY);

        provider.resetAll();
        provider.stubFor(post(urlEqualTo(PATH))
                .willReturn(aResponse().withStatus(200).withFixedDelay(2000).withBody("{}")));
        ResendEmailSender impatient = new ResendEmailSender(
                properties("QuickDish", null, Duration.ofMillis(300)));

        assertThatThrownBy(() -> impatient.send(message()))
                .as("the configured read timeout is applied")
                .isInstanceOf(EmailDeliveryException.class)
                .hasMessageContaining("a***@casa-verde.test");
    }

    /** One JSON string literal, so a body with newlines and quotes can be compared as data. */
    private static String quoted(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }
}
