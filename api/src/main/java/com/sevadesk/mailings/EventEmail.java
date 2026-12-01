package com.sevadesk.mailings;

import com.sevadesk.events.Event;
import com.sevadesk.platform.Tenant;
import org.springframework.web.util.HtmlUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;

/**
 * The announcement email for an event: subject with the event name, date and time; the flyer; the details; and
 * "Register" and "Sponsor / Donate" buttons. Written as simple tables with inline styles, which is what email apps
 * (Gmail, Outlook, Apple Mail) display reliably. A plain-text version goes along for apps that don't show HTML.
 */
final class EventEmail {

    record Content(String subject, String html, String text) {}

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.US);
    private static final DateTimeFormatter SHORT_DAY = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US);

    private EventEmail() {}

    /** "Gita Jayanti Celebration – Tue, Dec 15, 2026 at 10:00 AM" */
    static String subject(Event e, ZoneId zone) {
        ZonedDateTime start = e.getStartsAt().atZone(zone);
        return e.getTitle() + " – " + SHORT_DAY.format(start) + " at " + TIME.format(start);
    }

    /** "Tuesday, December 15, 2026 · 10:00 AM – 4:00 PM" (the end date too when it is another day) */
    static String when(Event e, ZoneId zone) {
        ZonedDateTime start = e.getStartsAt().atZone(zone);
        String s = DAY.format(start) + " · " + TIME.format(start);
        if (e.getEndsAt() != null) {
            ZonedDateTime end = e.getEndsAt().atZone(zone);
            s += " – " + (end.toLocalDate().equals(start.toLocalDate()) ? "" : DAY.format(end) + " · ") + TIME.format(end);
        }
        return s;
    }

    /**
     * @param firstName      the recipient's first name for the greeting (null: "Hare Krishna!")
     * @param unsubscribeUrl the recipient's own unsubscribe link (null in previews)
     */
    static Content render(Event e, Tenant temple, ZoneId zone, String baseUrl, String message, String firstName,
                          String unsubscribeUrl) {
        String subject = subject(e, zone);
        String when = when(e, zone);
        String eventUrl = baseUrl + "/events/" + e.getSlug();
        String registerUrl = e.getRegistrationUrl() != null && !e.getRegistrationUrl().isBlank() ? e.getRegistrationUrl()
                : baseUrl + "/register?event=" + URLEncoder.encode(e.getTitle(), StandardCharsets.UTF_8).replace("+", "%20");
        String donateUrl = baseUrl + "/donate";
        String picture = e.getPictureUrl() == null ? null
                : e.getPictureUrl().startsWith("http") ? e.getPictureUrl() : baseUrl + e.getPictureUrl();
        String brand = safeColor(temple.getPrimaryColor(), "#b5462b");
        String accent = safeColor(temple.getAccentColor(), "#e8890c");
        String address = address(temple);
        String greeting = firstName == null || firstName.isBlank() ? "Hare Krishna!" : "Hare Krishna, " + firstName.strip() + "!";

        StringBuilder h = new StringBuilder();
        h.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\">")
         .append("<title>").append(esc(subject)).append("</title></head>")
         .append("<body style=\"margin:0;padding:0;background:#f4f1ec;font-family:Helvetica,Arial,sans-serif;color:#1f1f29\">")
         .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"background:#f4f1ec\"><tr><td align=\"center\" style=\"padding:24px 12px\">")
         .append("<table role=\"presentation\" width=\"600\" cellpadding=\"0\" cellspacing=\"0\" style=\"max-width:600px;width:100%;background:#ffffff;border-radius:12px;overflow:hidden\">")
         // header bar with the temple's name
         .append("<tr><td style=\"background:").append(brand).append(";padding:16px 24px;color:#ffffff;font-size:18px;font-weight:bold\">")
         .append(esc(temple.getName())).append("</td></tr>");
        if (picture != null) {
            h.append("<tr><td style=\"padding:0\"><a href=\"").append(esc(eventUrl)).append("\"><img src=\"").append(esc(picture))
             .append("\" alt=\"").append(esc(e.getTitle())).append(" flyer\" width=\"600\" style=\"display:block;width:100%;max-width:600px;height:auto;border:0\"></a></td></tr>");
        }
        h.append("<tr><td style=\"padding:24px\">")
         .append("<p style=\"margin:0 0 12px;font-size:15px\">").append(esc(greeting)).append("</p>");
        if (message != null && !message.isBlank()) {
            h.append("<p style=\"margin:0 0 18px;font-size:15px;line-height:1.55;white-space:pre-line\">").append(esc(message.strip())).append("</p>");
        }
        h.append("<h1 style=\"margin:0 0 8px;font-size:24px;line-height:1.25;color:").append(brand).append("\">").append(esc(e.getTitle())).append("</h1>")
         .append("<p style=\"margin:0 0 4px;font-size:15px;font-weight:bold\">").append(esc(when)).append("</p>");
        if (e.getLocation() != null && !e.getLocation().isBlank()) {
            h.append("<p style=\"margin:0 0 14px;font-size:14px;color:#555\">").append(esc(e.getLocation())).append("</p>");
        }
        if (e.getSummary() != null && !e.getSummary().isBlank()) {
            h.append("<p style=\"margin:14px 0;font-size:15px;line-height:1.55\">").append(esc(e.getSummary())).append("</p>");
        }
        if (e.getDescription() != null && !e.getDescription().isBlank()) {
            // HTML written by temple staff in SevaDesk, as on the event's web page
            h.append("<div style=\"font-size:14px;line-height:1.6;color:#333\">").append(e.getDescription()).append("</div>");
        }
        if (e.isShowRegister() || e.isShowDonate()) {
            h.append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" style=\"margin:22px 0 6px\"><tr>");
            if (e.isShowRegister()) h.append(button(registerUrl, "Register", brand, "#ffffff"));
            if (e.isShowRegister() && e.isShowDonate()) h.append("<td style=\"width:12px\"></td>");
            if (e.isShowDonate()) h.append(button(donateUrl, "Sponsor / Donate", accent, "#ffffff"));
            h.append("</tr></table>");
        }
        h.append("<p style=\"margin:14px 0 0;font-size:13px\"><a href=\"").append(esc(eventUrl)).append("\" style=\"color:").append(brand)
         .append("\">See the event on our website</a></p>")
         .append("</td></tr>")
         // footer: who we are, why they get this, and how to stop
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
        t.append(e.getTitle()).append('\n').append(when).append('\n');
        if (e.getLocation() != null && !e.getLocation().isBlank()) t.append(e.getLocation()).append('\n');
        if (e.getSummary() != null && !e.getSummary().isBlank()) t.append('\n').append(e.getSummary()).append('\n');
        if (e.isShowRegister()) t.append("\nRegister: ").append(registerUrl);
        if (e.isShowDonate()) t.append("\nSponsor / Donate: ").append(donateUrl);
        t.append("\nEvent details").append(picture != null ? " and flyer" : "").append(": ").append(eventUrl)
         .append("\n\n-- ").append(temple.getName());
        if (address != null) t.append(", ").append(address);
        if (unsubscribeUrl != null) t.append("\nTo stop these emails: ").append(unsubscribeUrl);
        return new Content(subject, h.toString(), t.toString());
    }

    private static String button(String url, String label, String background, String color) {
        return "<td style=\"border-radius:999px;background:" + background + "\"><a href=\"" + esc(url)
                + "\" style=\"display:inline-block;padding:12px 22px;font-size:15px;font-weight:bold;color:" + color
                + ";text-decoration:none;border-radius:999px\">" + esc(label) + "</a></td>";
    }

    /** The temple's postal address from its website settings (US law asks for one in announcement emails). */
    @SuppressWarnings("unchecked")
    private static String address(Tenant t) {
        if (t.getSite() == null || !(t.getSite().get("contact") instanceof Map<?, ?> contact)) return null;
        Object a = ((Map<String, Object>) contact).get("address");
        return a instanceof String s && !s.isBlank() ? s : null;
    }

    private static String safeColor(String c, String fallback) {
        return c != null && c.matches("#[0-9a-fA-F]{3,8}") ? c : fallback;
    }

    private static String esc(String s) {
        return s == null ? "" : HtmlUtils.htmlEscape(s, "UTF-8");
    }
}
