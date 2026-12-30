package com.sevadesk.greetings;

import com.sevadesk.contacts.Contact;
import com.sevadesk.contacts.ContactRepository;
import com.sevadesk.contacts.Family;
import com.sevadesk.platform.Mailer;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Date;
import java.time.LocalDate;
import java.time.MonthDay;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Birthday wishes: every day at 6 AM (temple time), an email with blessings to every contact who has a birthday
 * that day, and to contacts whose spouse or child has one (birth dates from the contact profile). Only contacts who
 * are OK to email and have an address. Each person is greeted once a day, even if the same email is on more than one
 * contact. Someone born on 29 February is greeted on 28 February in other years. A hidden copy of each goes to the
 * temple's notification email (Settings), so the temple sees who was greeted.
 *
 * <p>The email is HTML with a plain-text copy. The temple's own words come from its website settings ("birthday"):
 * the deities' names, the signature, and an optional button (e.g. a donation page).
 */
@Component
public class BirthdayGreetings {

    private static final Logger log = LoggerFactory.getLogger(BirthdayGreetings.class);

    /** Who is greeted, and the contact whose email gets it. family: a spouse or child, not the devotee. */
    public record Greeting(UUID contactId, String email, String firstName, String fullName, String person, boolean family) {}

    /** The temple's words for the email (site settings "birthday"); any of them may be missing. */
    public record Settings(String deities, String signature, String buttonLabel, String buttonUrl) {
        public static Settings from(Map<String, Object> site, String temple) {
            Object b = site == null ? null : site.get("birthday");
            Map<?, ?> m = b instanceof Map<?, ?> map ? map : Map.of();
            return new Settings(text(m.get("deities"), "Their Lordships"),
                    text(m.get("signature"), "Your well wishers\n\n" + temple), text(m.get("buttonLabel"), null),
                    text(m.get("buttonUrl"), null));
        }

        private static String text(Object v, String fallback) {
            return v instanceof String s && !s.isBlank() ? s.strip() : fallback;
        }

        boolean hasButton() {
            return buttonLabel != null && buttonUrl != null && buttonUrl.startsWith("https://");
        }
    }

    /** One email, ready to send. */
    public record Letter(String subject, String text, String html) {}

    private final ContactRepository contacts;
    private final TenantRepository tenants;
    private final JdbcTemplate jdbc;
    private final Mailer mailer;

    BirthdayGreetings(ContactRepository contacts, TenantRepository tenants, JdbcTemplate jdbc, Mailer mailer) {
        this.contacts = contacts;
        this.tenants = tenants;
        this.jdbc = jdbc;
        this.mailer = mailer;
    }

    /** Every day at 6 AM (the temple's time zone, sevadesk.greetings.zone): today's birthdays get their email. */
    @Scheduled(cron = "0 0 6 * * *", zone = "${sevadesk.greetings.zone:America/New_York}")
    void sendTodaysGreetings() {
        if (!mailer.enabled()) {
            log.warn("Birthday greetings skipped: email is not set up");
            return;
        }
        for (var t : tenants.findByActiveTrue()) {
            try {
                TenantContext.runAs(t.toRef(), () -> {
                    int sent = sendFor(LocalDate.now(TenantContext.require().zone()));
                    log.info("Sent {} birthday greetings for {}", sent, t.getSlug());
                });
            } catch (RuntimeException e) {
                log.error("Birthday greetings failed for {}: {}", t.getSlug(), e.getMessage());
            }
        }
    }

    /** Sends today's greetings for the current temple that weren't sent yet. @return how many were sent */
    public int sendFor(LocalDate today) {
        var tenant = tenants.findById(TenantContext.require().id());
        String temple = tenant.map(t -> t.getName()).orElse("the temple");
        String copyTo = tenant.map(t -> t.getNotificationEmail()).orElse(null);
        Settings settings = Settings.from(tenant.map(t -> t.getSite()).orElse(null), temple);
        int sent = 0;
        for (Greeting g : due(today)) {
            int claimed = jdbc.update("""
                    insert into birthday_greeting (tenant_id, contact_id, person, email, greeting_date)
                    values (?, ?, ?, ?, ?) on conflict do nothing""",
                    TenantContext.require().id(), g.contactId(), g.person().toLowerCase(Locale.ROOT), g.email(), Date.valueOf(today));
            if (claimed == 0) continue;                       // already greeted today
            Letter letter = letter(g, temple, settings);
            if (mailer.sendHtmlWithCopy(g.email(), letter.subject(), letter.text(), letter.html(), copyTo)) {
                sent++;
            } else {
                // not handed to the mail server: let a later run try again
                jdbc.update("delete from birthday_greeting where email = ? and person = ? and greeting_date = ?",
                        g.email(), g.person().toLowerCase(Locale.ROOT), Date.valueOf(today));
            }
        }
        return sent;
    }

    List<Greeting> due(LocalDate today) {
        List<Greeting> due = new ArrayList<>();
        for (Contact c : contacts.findAll()) {
            if (!c.isConsentEmail() || c.getEmail() == null || c.getEmail().isBlank()) continue;
            String email = c.getEmail().strip().toLowerCase(Locale.ROOT);
            String first = c.getFirstName() == null || c.getFirstName().isBlank() ? "devotee" : c.getFirstName().strip();
            String full = c.getFullName() == null || c.getFullName().isBlank() ? first : c.getFullName().strip();
            if (isBirthday(c.getBirthDate(), today)) due.add(new Greeting(c.getId(), email, first, full, first, false));
            Family family = c.getFamily();
            List<Family.Member> members = new ArrayList<>();
            if (family.spouse() != null) members.add(family.spouse());
            members.addAll(family.children());
            for (Family.Member m : members) {
                if (m.name() != null && !m.name().isBlank() && isBirthday(m.birthDate(), today)) {
                    due.add(new Greeting(c.getId(), email, first, full, m.name().strip(), true));
                }
            }
        }
        return due;
    }

    static boolean isBirthday(LocalDate born, LocalDate today) {
        if (born == null) return false;
        MonthDay b = MonthDay.from(born);
        if (b.equals(MonthDay.from(today))) return true;
        return b.equals(MonthDay.of(2, 29)) && !today.isLeapYear() && MonthDay.from(today).equals(MonthDay.of(2, 28));
    }

    static final String VERSE = "May there be good fortune throughout the universe, and may all envious persons be "
            + "pacified. May all living entities become calm by practicing bhakti-yoga, for by accepting devotional "
            + "service they will think of each other’s welfare. Therefore let us all engage in the service of the "
            + "supreme transcendence, Lord Śrī Kṛṣṇa, and always remain absorbed in thought of Him.";
    static final String VERSE_SOURCE = "SB 5.18.9";
    static final String OPT_OUT = "If you would rather not receive these emails, just reply and let us know.";
    static final String[] MANTRA = {"Hare Kṛṣṇa Hare Kṛṣṇa Kṛṣṇa Kṛṣṇa Hare Hare",
            "Hare Rāma Hare Rāma Rāma Rāma Hare Hare"};

    /** The birthday email for one person: to the contact, about themselves or their spouse or child. */
    public static Letter letter(Greeting g, String temple, Settings s) {
        String subject = "Birthday blessings from " + s.deities() + " – " + temple + ".";
        String whom = g.family() ? g.person() : "you";
        String whose = g.family() ? possessive(g.person()) : "your";
        String wish = g.family() ? "Wishing " + g.person() + " a very Happy Birthday!" : "Wishing you a very Happy Birthday!";
        String blessing = "We pray that " + s.deities() + " shower Their divine blessings upon " + whom
                + " today, granting " + (g.family() ? "them" : "you") + " peace, prosperity, and deep spiritual "
                + "fulfillment. To celebrate " + whose + " special day, we are offering a special puja to Their "
                + "Lordships for " + whose + " spiritual welfare.";
        String inspiration = "We hope you find inspiration in this auspicious prayer spoken by Prahlad Maharaja to Lord Nrsimhadev:";
        String thanks = "Thank you for your kind friendship and dedicated support of " + temple + ".";

        StringBuilder t = new StringBuilder();
        t.append("Respected ").append(g.fullName()).append(",\n\n")
                .append("Please accept our humble obeisances and best wishes.\nAll glories to Srila Prabhupada!\n\n")
                .append(wish).append("\n\n").append(blessing).append("\n\n").append(inspiration).append("\n\n")
                .append("“").append(VERSE).append("” (").append(VERSE_SOURCE).append(")\n\n")
                .append(thanks).append("\n\n")
                .append("Please Chant:\n").append(MANTRA[0]).append("\n").append(MANTRA[1]).append("\n...and be happy.\n\n")
                .append(s.signature()).append("\n");
        if (s.hasButton()) t.append("\n").append(s.buttonLabel()).append(": ").append(s.buttonUrl()).append("\n");
        t.append("\n").append(OPT_OUT).append("\n");

        String p = "<p style=\"margin:0 0 16px\">";
        StringBuilder h = new StringBuilder();
        h.append("<!DOCTYPE html><html><body style=\"margin:0;padding:0;background:#f6f3ec\">")
                .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"background:#f6f3ec\"><tr><td align=\"center\" style=\"padding:24px 12px\">")
                .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"max-width:600px;background:#ffffff;border-radius:10px\">")
                .append("<tr><td style=\"padding:28px 28px 8px;font-family:Georgia,'Times New Roman',serif;font-size:16px;line-height:1.6;color:#2b2b2b\">")
                .append(p).append("Respected ").append(esc(g.fullName())).append(",</p>")
                .append(p).append("Please accept our humble obeisances and best wishes.<br>All glories to Srila Prabhupada!</p>")
                .append("<p style=\"margin:0 0 16px;font-size:20px;color:#a3201c\"><b>").append(esc(wish)).append("</b></p>")
                .append(p).append(esc(blessing)).append("</p>")
                .append(p).append(esc(inspiration)).append("</p>")
                .append("<blockquote style=\"margin:0 0 16px;padding:12px 16px;border-left:3px solid #d4a72c;background:#fbf3dc;font-style:italic\">“")
                .append(esc(VERSE)).append("” <span style=\"font-style:normal;white-space:nowrap\">(").append(VERSE_SOURCE).append(")</span></blockquote>")
                .append(p).append(esc(thanks)).append("</p>")
                .append(p).append("Please Chant:<br><b>").append(MANTRA[0]).append("<br>").append(MANTRA[1]).append("</b><br>...and be happy.</p>")
                .append("<p style=\"margin:0 0 20px\">").append(esc(s.signature()).replace("\n", "<br>")).append("</p>");
        if (s.hasButton()) {
            h.append("<p style=\"margin:0 0 24px\"><a href=\"").append(esc(s.buttonUrl()))
                    .append("\" style=\"display:inline-block;padding:12px 24px;border-radius:8px;background:#a3201c;color:#ffffff;")
                    .append("text-decoration:none;font-family:Arial,sans-serif;font-size:16px;font-weight:bold\">")
                    .append(esc(s.buttonLabel())).append("</a></p>");
        }
        h.append("<p style=\"margin:0 0 20px;font-family:Arial,sans-serif;font-size:12px;line-height:1.5;color:#8a8a8a\">")
                .append(esc(OPT_OUT)).append("</p>");
        h.append("</td></tr></table></td></tr></table></body></html>");
        return new Letter(subject, t.toString(), h.toString());
    }

    private static String possessive(String name) {
        return name.endsWith("s") ? name + "’" : name + "’s";
    }

    private static String esc(String s) {
        return org.springframework.web.util.HtmlUtils.htmlEscape(s);
    }
}
