package com.sevadesk.sadhana;

import com.sevadesk.contacts.Contact;
import com.sevadesk.contacts.ContactRepository;
import com.sevadesk.contacts.DevoteeStatus;
import com.sevadesk.platform.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Monthly sadhana reports. Each one is filed under the devotee's contact, which is updated from the form, or created
 * if the temple doesn't have them yet. Sending the form again for the same month replaces the earlier answers.
 */
@Service
public class SadhanaReports {

    public static final List<Integer> ROUNDS = List.of(1, 2, 4, 8, 16);
    public static final Set<DevoteeStatus> STATUSES = Set.of(DevoteeStatus.FIRST_INITIATED,
            DevoteeStatus.SECOND_INITIATED, DevoteeStatus.SHELTER, DevoteeStatus.PRACTICING);

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9 ()\\-.]{7,30}$");

    /** What the devotee filled in. Boxed values are null when not answered. */
    public record Submission(YearMonth month, String firstName, String lastName, DevoteeStatus status,
                             String initiatedName, String email, String phone, Integer rounds, Boolean makesUpRounds,
                             Boolean followsPrinciples, String principlesDifficulty, Boolean offersBhoga,
                             String bhogaDifficulty, Boolean readsDaily, String readingDifficulty, Boolean feelsBliss,
                             String assistance) {}

    public record Report(UUID id, UUID contactId, LocalDate month, String firstName, String lastName,
                         String initiatedName, String devoteeStatus, String email, String phone, int rounds,
                         boolean makesUpRounds, boolean followsPrinciples, String principlesDifficulty,
                         boolean offersBhoga, String bhogaDifficulty, boolean readsDaily, String readingDifficulty,
                         boolean feelsBliss, String assistance, Instant sentAt) {}

    private final ContactRepository contacts;
    private final JdbcTemplate jdbc;

    SadhanaReports(ContactRepository contacts, JdbcTemplate jdbc) {
        this.contacts = contacts;
        this.jdbc = jdbc;
    }

    /** This month where the temple is. */
    public YearMonth currentMonth() {
        return YearMonth.now(TenantContext.require().zone());
    }

    /** @throws IllegalArgumentException with a message for the devotee when something is missing or wrong */
    @Transactional
    public void submit(Submission s) {
        check(s);
        var contact = contacts.saveAndFlush(contactFor(s));
        jdbc.update("""
                insert into sadhana_report (tenant_id, contact_id, report_month, first_name, last_name, person_key,
                    initiated_name, devotee_status, email, phone, rounds, makes_up_rounds, follows_principles,
                    principles_difficulty, offers_bhoga, bhoga_difficulty, reads_daily, reading_difficulty,
                    feels_bliss, assistance)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                on conflict (tenant_id, contact_id, report_month, person_key) do update set
                    first_name = excluded.first_name, last_name = excluded.last_name,
                    initiated_name = excluded.initiated_name, devotee_status = excluded.devotee_status,
                    email = excluded.email, phone = excluded.phone, rounds = excluded.rounds,
                    makes_up_rounds = excluded.makes_up_rounds, follows_principles = excluded.follows_principles,
                    principles_difficulty = excluded.principles_difficulty, offers_bhoga = excluded.offers_bhoga,
                    bhoga_difficulty = excluded.bhoga_difficulty, reads_daily = excluded.reads_daily,
                    reading_difficulty = excluded.reading_difficulty, feels_bliss = excluded.feels_bliss,
                    assistance = excluded.assistance, updated_at = now()""",
                TenantContext.require().id(), contact.getId(), s.month().atDay(1), tidy(s.firstName()),
                tidy(s.lastName()), nameKey(s), tidy(s.initiatedName()), s.status().name(), email(s),
                tidy(s.phone()), s.rounds(), s.makesUpRounds(), s.followsPrinciples(), text(s.principlesDifficulty()),
                s.offersBhoga(), text(s.bhogaDifficulty()), s.readsDaily(), text(s.readingDifficulty()),
                s.feelsBliss(), text(s.assistance()));
    }

    @Transactional(readOnly = true)
    public List<Report> list(YearMonth month) {
        return jdbc.query("select * from sadhana_report where report_month = ? order by person_key, created_at",
                (rs, i) -> new Report(rs.getObject("id", UUID.class), rs.getObject("contact_id", UUID.class),
                        rs.getObject("report_month", LocalDate.class), rs.getString("first_name"),
                        rs.getString("last_name"), rs.getString("initiated_name"), rs.getString("devotee_status"),
                        rs.getString("email"), rs.getString("phone"), rs.getInt("rounds"),
                        rs.getBoolean("makes_up_rounds"), rs.getBoolean("follows_principles"),
                        rs.getString("principles_difficulty"), rs.getBoolean("offers_bhoga"),
                        rs.getString("bhoga_difficulty"), rs.getBoolean("reads_daily"),
                        rs.getString("reading_difficulty"), rs.getBoolean("feels_bliss"), rs.getString("assistance"),
                        rs.getTimestamp("updated_at").toInstant()),
                month.atDay(1));
    }

    @Transactional
    public boolean delete(UUID id) {
        return jdbc.update("delete from sadhana_report where id = ?", id) > 0;
    }

    // ---- the contact ----------------------------------------------------------------------------------------------

    /**
     * Tried in order: same email and first name; same full name; same email (a family sharing one address).
     *
     * The form needs no sign-in, and the app shows a contact's records to whoever confirms its email address. So an
     * email address already on a contact is never replaced here: knowing someone's name must not be enough to take
     * over their record. The address typed on the form is kept with the report.
     */
    private Contact contactFor(Submission s) {
        String email = email(s);
        String first = tidy(s.firstName());
        var sameEmail = contacts.findAllByEmailIgnoreCase(email).stream()
                .sorted(Comparator.comparing(Contact::getCreatedAt)).toList();
        var samePerson = sameEmail.stream().filter(c -> first.equalsIgnoreCase(tidy(c.getFirstName()))).findFirst();
        if (samePerson.isPresent()) {
            var c = samePerson.get();
            c.setLastName(tidy(s.lastName()));
            return update(c, s, true);
        }
        var sameName = contacts.findFirstByFullName(nameKey(s));
        if (sameName.isPresent()) {
            var c = sameName.get();
            boolean noEmail = tidy(c.getEmail()) == null;
            if (noEmail) c.setEmail(email);
            return update(c, s, noEmail);
        }
        if (!sameEmail.isEmpty()) return update(sameEmail.getFirst(), s, true);   // keeps the name it has

        var c = new Contact(first, tidy(s.lastName()));
        c.setEmail(email);
        c.setCustomFields(new HashMap<>(Map.of("source", "monthly sadhana form")));
        return update(c, s, true);
    }

    private static Contact update(Contact c, Submission s, boolean replacePhone) {
        if (replacePhone || tidy(c.getPhone()) == null) c.setPhone(tidy(s.phone()));
        c.setDevoteeStatus(s.status());
        if (tidy(s.initiatedName()) != null) c.setInitiatedName(tidy(s.initiatedName()));
        return c;
    }

    // ---- checks ---------------------------------------------------------------------------------------------------

    private void check(Submission s) {
        var now = currentMonth();
        if (s.month() == null) throw bad("Please choose the month and year.");
        if (s.month().isAfter(now)) throw bad("That month hasn't started yet. Please choose this month or an earlier one.");
        if (s.month().getYear() < now.getYear() - 1) throw bad("Please choose this year or last year.");
        if (tidy(s.firstName()) == null || tidy(s.lastName()) == null) throw bad("Please enter your first and last name.");
        if (s.firstName().length() > 100 || s.lastName().length() > 100
                || (s.initiatedName() != null && s.initiatedName().length() > 100)) throw bad("Please shorten the name.");
        if (s.status() == null || !STATUSES.contains(s.status())) throw bad("Please choose your initiation status.");
        if (tidy(s.email()) == null || email(s).length() > 254 || !EMAIL.matcher(email(s)).matches())
            throw bad("Please enter a valid email address.");
        if (tidy(s.phone()) == null || !PHONE.matcher(tidy(s.phone())).matches())
            throw bad("Please enter your phone number, e.g. +1 732 555 0100.");
        if (s.rounds() == null || !ROUNDS.contains(s.rounds())) throw bad("Please choose how many rounds you chant every day.");
        if (s.makesUpRounds() == null) throw bad("Please answer whether you make up missed rounds.");
        if (s.followsPrinciples() == null) throw bad("Please answer the question about the four regulative principles.");
        if (s.offersBhoga() == null) throw bad("Please answer the question about offering bhoga and prasadam.");
        if (s.readsDaily() == null) throw bad("Please answer the question about reading and hearing.");
        if (s.feelsBliss() == null) throw bad("Please answer whether you are feeling bliss in Krishna consciousness.");
        for (String t : new String[]{s.principlesDifficulty(), s.bhogaDifficulty(), s.readingDifficulty(), s.assistance()}) {
            if (t != null && t.length() > 2000) throw bad("Please keep each comment under 2,000 characters.");
        }
    }

    private static IllegalArgumentException bad(String message) {
        return new IllegalArgumentException(message);
    }

    private static String email(Submission s) {
        return s.email().strip().toLowerCase(Locale.ROOT);
    }

    /** As ContactRepository.findFirstByFullName compares names. */
    private static String nameKey(Submission s) {
        return (tidy(s.firstName()) + " " + tidy(s.lastName())).toLowerCase(Locale.ROOT);
    }

    /** One line: outer spaces removed, inner ones single; null when empty. */
    private static String tidy(String s) {
        return s == null || s.isBlank() ? null : s.strip().replaceAll("\\s+", " ");
    }

    private static String text(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
