package ph.quickdish.api.identity;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.mail.EmailKind;
import ph.quickdish.api.common.mail.EmailMessage;
import ph.quickdish.api.common.mail.EmailTemplates;
import ph.quickdish.api.common.time.BusinessZone;

/**
 * Turns an issued credential link into the message that carries it. This is the only place in the service that
 * puts a plaintext token into a string, which keeps the review surface for "can a token leak?" to one file.
 */
@Component
public class StaffEmails {

    private static final DateTimeFormatter EXPIRY =
            DateTimeFormatter.ofPattern("d MMMM yyyy 'at' h:mm a", Locale.ENGLISH);

    private final EmailTemplates templates;
    private final StaffConsoleLinks links;

    StaffEmails(EmailTemplates templates, StaffConsoleLinks links) {
        this.templates = templates;
        this.links = links;
    }

    /** "Set up your QuickDish account for Casa Verde." */
    public EmailMessage invitation(String recipient, String displayName, String restaurantName,
            String restaurantSlug, String token, Instant expiresAt) {
        Map<String, String> values = values(displayName, restaurantName, links.inviteUrl(restaurantSlug, token),
                expiresAt);
        return new EmailMessage(recipient, "Set up your QuickDish account for " + restaurantName,
                templates.render("staff-invite.txt", values), templates.render("staff-invite.html", values),
                EmailKind.STAFF_INVITE);
    }

    /** "Reset your QuickDish password." */
    public EmailMessage passwordReset(String recipient, String displayName, String restaurantName,
            String restaurantSlug, String token, Instant expiresAt) {
        Map<String, String> values = values(displayName, restaurantName,
                links.passwordResetUrl(restaurantSlug, token), expiresAt);
        return new EmailMessage(recipient, "Reset your QuickDish password",
                templates.render("staff-password-reset.txt", values),
                templates.render("staff-password-reset.html", values), EmailKind.STAFF_PASSWORD_RESET);
    }

    private static Map<String, String> values(String displayName, String restaurantName, String link,
            Instant expiresAt) {
        return Map.of(
                "name", displayName,
                "restaurant", restaurantName,
                "link", link,
                "expiry", EXPIRY.format(expiresAt.atZone(BusinessZone.ID)));
    }
}
