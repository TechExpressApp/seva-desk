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
import java.time.LocalTime;
import java.time.MonthDay;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Birthday wishes: from 6 AM (temple time) each day, an email with blessings to every contact who has a birthday
 * that day, and to contacts whose spouse or child has one (birth dates from the contact profile). Only contacts who
 * are OK to email and have an address. Each person is greeted once a day, even if the same email is on more than one
 * contact. Someone born on 29 February is greeted on 28 February in other years.
 */
@Component
public class BirthdayGreetings {

    private static final Logger log = LoggerFactory.getLogger(BirthdayGreetings.class);
    static final LocalTime SEND_FROM = LocalTime.of(6, 0);

    /** Who is greeted, and the contact whose email gets it. family: a spouse or child, not the devotee. */
    record Greeting(UUID contactId, String email, String firstName, String person, boolean family) {}

    private final ContactRepository contacts;
    private final TenantRepository tenants;
    private final JdbcTemplate jdbc;
    private final Mailer mailer;
    /** The day each temple's greetings were last done, so the check every 10 minutes is cheap */
    private final Map<UUID, LocalDate> done = new ConcurrentHashMap<>();

    BirthdayGreetings(ContactRepository contacts, TenantRepository tenants, JdbcTemplate jdbc, Mailer mailer) {
        this.contacts = contacts;
        this.tenants = tenants;
        this.jdbc = jdbc;
        this.mailer = mailer;
    }

    @Scheduled(cron = "0 */10 * * * *")
    void tick() {
        if (!mailer.enabled()) return;
        for (var t : tenants.findByActiveTrue()) {
            try {
                TenantContext.runAs(t.toRef(), () -> {
                    var zone = TenantContext.require().zone();
                    LocalDate today = LocalDate.now(zone);
                    if (LocalTime.now(zone).isBefore(SEND_FROM) || today.equals(done.get(t.getId()))) return;
                    int sent = sendFor(today);
                    done.put(t.getId(), today);
                    if (sent > 0) log.info("Sent {} birthday greetings for {}", sent, t.getSlug());
                });
            } catch (RuntimeException e) {
                log.error("Birthday greetings failed for {}: {}", t.getSlug(), e.getMessage());
            }
        }
    }

    /** Sends today's greetings for the current temple that weren't sent yet. @return how many were sent */
    public int sendFor(LocalDate today) {
        String temple = tenants.findById(TenantContext.require().id()).map(t -> t.getName()).orElse("the temple");
        int sent = 0;
        for (Greeting g : due(today)) {
            int claimed = jdbc.update("""
                    insert into birthday_greeting (tenant_id, contact_id, person, email, greeting_date)
                    values (?, ?, ?, ?, ?) on conflict do nothing""",
                    TenantContext.require().id(), g.contactId(), g.person().toLowerCase(Locale.ROOT), g.email(), Date.valueOf(today));
            if (claimed == 0) continue;                       // already greeted today
            if (mailer.send(g.email(), subject(g), body(g, temple))) {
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
            if (isBirthday(c.getBirthDate(), today)) due.add(new Greeting(c.getId(), email, first, first, false));
            Family family = c.getFamily();
            List<Family.Member> members = new ArrayList<>();
            if (family.spouse() != null) members.add(family.spouse());
            members.addAll(family.children());
            for (Family.Member m : members) {
                if (m.name() != null && !m.name().isBlank() && isBirthday(m.birthDate(), today)) {
                    due.add(new Greeting(c.getId(), email, first, m.name().strip(), true));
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

    private static String subject(Greeting g) {
        return g.family() ? "Happy birthday to " + g.person() + "!" : "Happy birthday, " + g.person() + "!";
    }

    private static String body(Greeting g, String temple) {
        String who = g.family() ? g.person() : "you";
        return "Hare Krishna " + g.firstName() + ",\n\n"
                + "On behalf of everyone at " + temple + ", we wish " + who + " a very happy birthday!\n\n"
                + "May Lord Krishna shower His blessings on " + (g.family() ? g.person() : "you")
                + ", and grant good health, happiness and ever-increasing devotion in the year ahead.\n\n"
                + "With love and blessings,\n" + temple + "\n\n"
                + "If you would rather not receive these emails, just reply and let us know.\n";
    }
}
