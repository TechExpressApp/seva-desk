package com.sevadesk.mailings;

import com.sevadesk.platform.Tenant;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.sevadesk.mailings.EventEmail.address;
import static com.sevadesk.mailings.EventEmail.button;
import static com.sevadesk.mailings.EventEmail.esc;
import static com.sevadesk.mailings.EventEmail.safeColor;

/**
 * An email to contacts written on the Contacts page: the temple's name, an optional flyer, a greeting, the text
 * (web addresses in it become links), an optional button, and the footer with the address and unsubscribe link.
 * Same simple-table layout as the event emails, plus a plain-text version.
 */
final class GeneralEmail {

    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\"]+[^\\s<>\".,;:!?)\\]]");

    private GeneralEmail() {}

    /**
     * @param flyerUrl       full address of the flyer image, or null
     * @param buttonLabel    the button's words, or null for no button
     * @param firstName      the recipient's first name for the greeting (null: "Hare Krishna!")
     * @param unsubscribeUrl the recipient's own unsubscribe link (null in previews)
     */
    static EventEmail.Content render(Tenant temple, String subject, String message, String flyerUrl, String buttonLabel,
                                     String buttonUrl, String firstName, String unsubscribeUrl) {
        String brand = safeColor(temple.getPrimaryColor(), "#b5462b");
        String address = address(temple);
        String greeting = firstName == null || firstName.isBlank() ? "Hare Krishna!" : "Hare Krishna, " + firstName.strip() + "!";
        boolean hasButton = buttonLabel != null && !buttonLabel.isBlank() && buttonUrl != null && !buttonUrl.isBlank();

        StringBuilder h = new StringBuilder();
        h.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\">")
         .append("<title>").append(esc(subject)).append("</title></head>")
         .append("<body style=\"margin:0;padding:0;background:#f4f1ec;font-family:Helvetica,Arial,sans-serif;color:#1f1f29\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"background:#f4f1ec\"><tr><td align=\"center\" style=\"padding:24px 12px\">")
         .append("<table role=\"presentation\" width=\"600\" cellpadding=\"0\" cellspacing=\"0\" style=\"max-width:600px;width:100%;background:#ffffff;border-radius:12px;overflow:hidden\">")
         .append("<tr><td style=\"background:").append(brand).append(";padding:16px 24px;color:#ffffff;font-size:18px;font-weight:bold\">")
         .append(esc(temple.getName())).append("</td></tr>");
        if (flyerUrl != null) {
            String img = "<img src=\"" + esc(flyerUrl) + "\" alt=\"" + esc(subject) + "\" width=\"600\" "
                    + "style=\"display:block;width:100%;max-width:600px;height:auto;border:0\">";
            h.append("<tr><td style=\"padding:0\">")
             .append(hasButton ? "<a href=\"" + esc(buttonUrl) + "\">" + img + "</a>" : img).append("</td></tr>");
        }
        h.append("<tr><td style=\"padding:24px\">")
         .append("<p style=\"margin:0 0 12px;font-size:15px\">").append(esc(greeting)).append("</p>");
        if (message != null && !message.isBlank()) {
            h.append("<p style=\"margin:0 0 18px;font-size:15px;line-height:1.6;white-space:pre-line\">")
             .append(linkify(message.strip(), brand)).append("</p>");
        }
        if (hasButton) {
            h.append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" style=\"margin:18px 0 6px\"><tr>")
             .append(button(buttonUrl, buttonLabel.strip(), brand, "#ffffff")).append("</tr></table>");
        }
        h.append("</td></tr>")
         .append("<tr><td style=\"padding:18px 24px;background:#faf8f5;font-size:12px;line-height:1.5;color:#777\">")
         .append(esc(temple.getName()));
        if (address != null) h.append(" · ").append(esc(address));
        h.append("<br>You are receiving this because you agreed to hear from us by email.");
        if (unsubscribeUrl != null) {
            h.append(" <a href=\"").append(esc(unsubscribeUrl)).append("\" style=\"color:#777\">Unsubscribe</a>");
        }
        h.append("</td></tr></table></td></tr></table></body></html>");

        StringBuilder t = new StringBuilder();
        t.append(greeting).append("\n\n");
        if (message != null && !message.isBlank()) t.append(message.strip()).append("\n\n");
        if (hasButton) t.append(buttonLabel.strip()).append(": ").append(buttonUrl).append("\n\n");
        if (flyerUrl != null) t.append("Flyer: ").append(flyerUrl).append("\n\n");
        t.append("-- ").append(temple.getName());
        if (address != null) t.append(", ").append(address);
        if (unsubscribeUrl != null) t.append("\nTo stop these emails: ").append(unsubscribeUrl);
        return new EventEmail.Content(subject, h.toString(), t.toString());
    }

    /** Escapes the text and turns web addresses into links. */
    static String linkify(String text, String color) {
        StringBuilder out = new StringBuilder();
        Matcher m = URL.matcher(text);
        int at = 0;
        while (m.find()) {
            out.append(esc(text.substring(at, m.start())));
            String url = m.group();
            out.append("<a href=\"").append(esc(url)).append("\" style=\"color:").append(color).append("\">").append(esc(url)).append("</a>");
            at = m.end();
        }
        return out.append(esc(text.substring(at))).toString();
    }
}
