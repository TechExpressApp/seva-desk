package com.sevadesk.website;

import com.sevadesk.contacts.Contact;
import com.sevadesk.contacts.ContactMatcher;
import com.sevadesk.contacts.ContactRepository;
import com.sevadesk.platform.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * People who use "Ask Prabhuji" (name and an email or WhatsApp number), and how many questions each has asked and
 * what the answers cost, per day. Days are the temple's own calendar days.
 * Each visitor is also a contact (source "Ask Prabhuji"), found by email or phone or else created; email/WhatsApp
 * consent is given only by ticking "Keep me updated", and only to a contact this form creates: anyone can type any
 * email address, so the form never turns consent on for someone already in the contacts (they may have unsubscribed).
 */
@Component
class ChatVisitors {

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    /** What a visitor typed, checked and tidied: email in lower case, WhatsApp as + and digits. */
    record Details(String fullName, String email, String whatsapp) {}

    static final String SOURCE = "Ask Prabhuji";

    private final JdbcTemplate jdbc;
    private final ContactMatcher matcher;
    private final ContactRepository contacts;

    ChatVisitors(JdbcTemplate jdbc, ContactMatcher matcher, ContactRepository contacts) {
        this.jdbc = jdbc;
        this.matcher = matcher;
        this.contacts = contacts;
    }

    /** The details, or empty when the name is missing or neither a valid email nor a valid WhatsApp number is given. */
    static Optional<Details> check(String fullName, String email, String whatsapp) {
        String name = fullName == null ? "" : fullName.strip().replaceAll("\\s+", " ");
        if (name.length() < 2 || name.length() > 100) return Optional.empty();
        String mail = email == null || email.isBlank() ? null : email.strip().toLowerCase(Locale.ROOT);
        if (mail != null && (mail.length() > 200 || !EMAIL.matcher(mail).matches())) return Optional.empty();
        String phone = null;
        if (whatsapp != null && !whatsapp.isBlank()) {
            String digits = whatsapp.replaceAll("[^0-9]", "");
            if (digits.length() < 7 || digits.length() > 15) return Optional.empty();
            phone = (whatsapp.strip().startsWith("+") ? "+" : "") + digits;
        }
        if (mail == null && phone == null) return Optional.empty();
        return Optional.of(new Details(name, mail, phone));
    }

    /**
     * The visitor with this email or WhatsApp number (so the daily limit follows the person), or a new one,
     * linked to their contact. updates: they ticked "Keep me updated about temple events".
     */
    @Transactional
    UUID register(Details d, boolean updates) {
        UUID id = null;
        for (int attempt = 0; id == null && attempt < 2; attempt++) {
            List<UUID> found = jdbc.queryForList("""
                    select id from chat_visitor where email = ? or whatsapp = ?
                    order by created_at limit 1""", UUID.class, d.email(), d.whatsapp());   // "= null" never matches
            if (!found.isEmpty()) {
                id = found.get(0);
                jdbc.update("update chat_visitor set full_name = ?, last_seen_at = now() where id = ?", d.fullName(), id);
            } else {
                // signed in at the same moment from two places: the second insert does nothing and finds the first
                List<UUID> created = jdbc.queryForList("""
                        insert into chat_visitor (tenant_id, full_name, email, whatsapp) values (?, ?, ?, ?)
                        on conflict do nothing returning id""",
                        UUID.class, TenantContext.require().id(), d.fullName(), d.email(), d.whatsapp());
                if (!created.isEmpty()) id = created.get(0);
            }
        }
        if (id == null) throw new IllegalStateException("Could not register chat visitor");
        linkContact(id, d, updates);
        return id;
    }

    /** The visitor's contact: the one already linked, else one with the same email or phone, else a new one. */
    private void linkContact(UUID visitor, Details d, boolean updates) {
        List<UUID> linked = jdbc.queryForList("select contact_id from chat_visitor where id = ? and contact_id is not null",
                UUID.class, visitor);
        var details = ContactMatcher.DonorDetails.fromFullName(d.fullName(), d.email(), d.whatsapp());
        Contact c = linked.isEmpty() ? null : contacts.findById(linked.get(0)).orElse(null);
        if (c == null) {
            // by email or phone only (a phone shared by a family counts only with the same first name), never by name
            c = matcher.find(details, true)
                    .filter(m -> m.matchedBy() == ContactMatcher.MatchedBy.EMAIL || m.matchedBy() == ContactMatcher.MatchedBy.PHONE)
                    .map(ContactMatcher.Match::contact)
                    .orElse(null);
        }
        boolean created = c == null;
        if (created) {
            c = new Contact(details.firstName(), details.lastName());
            c.setConsentEmail(false);                        // a new contact's consent defaults to yes: not here
            c.setConsentWhatsapp(false);
            var fields = new java.util.HashMap<String, Object>();
            fields.put("source", SOURCE);
            c.setCustomFields(fields);
        }
        if (c.getEmail() == null && d.email() != null) c.setEmail(d.email());
        if (c.getPhone() == null && d.whatsapp() != null) c.setPhone(d.whatsapp());
        if (updates && created) {
            if (d.email() != null) c.setConsentEmail(true);
            if (d.whatsapp() != null) c.setConsentWhatsapp(true);
        }
        c = contacts.saveAndFlush(c);                       // written now: the link below is plain SQL
        jdbc.update("update chat_visitor set contact_id = ? where id = ?", c.getId(), visitor);
    }

    boolean exists(UUID visitor) {
        return jdbc.update("update chat_visitor set last_seen_at = now() where id = ?", visitor) == 1;
    }

    int questions(UUID visitor, LocalDate day) {
        List<Integer> n = jdbc.queryForList("select questions from chat_usage where visitor_id = ? and day = ?",
                Integer.class, visitor, day);
        return n.isEmpty() ? 0 : n.get(0);
    }

    /** What the temple's answers have cost so far on this day, in millionths of a US dollar. */
    long spentMicros(LocalDate day) {
        Long sum = jdbc.queryForObject("select coalesce(sum(cost_micros), 0) from chat_usage where tenant_id = ? and day = ?",
                Long.class, TenantContext.require().id(), day);
        return sum == null ? 0 : sum;
    }

    void record(UUID visitor, LocalDate day, long costMicros) {
        jdbc.update("""
                insert into chat_usage (tenant_id, visitor_id, day, questions, cost_micros) values (?, ?, ?, 1, ?)
                on conflict (visitor_id, day) do update
                set questions = chat_usage.questions + 1, cost_micros = chat_usage.cost_micros + excluded.cost_micros""",
                TenantContext.require().id(), visitor, day, costMicros);
    }
}
