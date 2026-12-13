package ph.quickdish.api.common.mail;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Renders a classpath template by replacing every {@code {placeholder}} with a supplied value. Two message kinds
 * with four placeholders each do not justify a template engine, and every dependency added to this service is a
 * dependency in the payment path's process.
 *
 * <p>A template whose name ends in {@code .html} has every substitution HTML-escaped, so a restaurant or person
 * name cannot inject markup; the {@code .txt} variant is left exactly as the sender typed it. A placeholder that
 * is still unreplaced after substitution fails loudly, because a mail with {@code {link}} in it is worse than no
 * mail at all.
 */
@Component
public class EmailTemplates {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z][a-zA-Z0-9]*)}");
    private static final String ROOT = "email/";

    private final Map<String, String> cache = new ConcurrentHashMap<>();

    /**
     * Renders {@code email/<name>} with the given values.
     *
     * @param name the resource name under {@code email/}, for example {@code staff-invite.txt}
     * @throws IllegalStateException when the resource is missing
     * @throws IllegalArgumentException when a placeholder has no value
     */
    public String render(String name, Map<String, String> values) {
        String template = cache.computeIfAbsent(name, EmailTemplates::load);
        boolean html = name.endsWith(".html");
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder rendered = new StringBuilder(template.length() + 64);
        while (matcher.find()) {
            String key = matcher.group(1);
            String value = values.get(key);
            if (value == null) {
                throw new IllegalArgumentException(
                        "Email template %s has no value for placeholder %s".formatted(name, key));
            }
            matcher.appendReplacement(rendered, Matcher.quoteReplacement(html ? escapeHtml(value) : value));
        }
        matcher.appendTail(rendered);
        return rendered.toString();
    }

    private static String load(String name) {
        try (InputStream stream = EmailTemplates.class.getClassLoader().getResourceAsStream(ROOT + name)) {
            if (stream == null) {
                throw new IllegalStateException("Email template " + ROOT + name + " is missing");
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Email template " + ROOT + name + " could not be read", e);
        }
    }

    private static String escapeHtml(String value) {
        StringBuilder escaped = new StringBuilder(value.length() + 16);
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '&' -> escaped.append("&amp;");
                case '<' -> escaped.append("&lt;");
                case '>' -> escaped.append("&gt;");
                case '"' -> escaped.append("&quot;");
                case '\'' -> escaped.append("&#39;");
                default -> escaped.append(character);
            }
        }
        return escaped.toString();
    }
}
