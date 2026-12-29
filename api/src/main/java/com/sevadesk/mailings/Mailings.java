package com.sevadesk.mailings;

import com.sevadesk.events.Event;
import com.sevadesk.events.EventService;
import com.sevadesk.platform.Mailer;
import com.sevadesk.platform.Tenant;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Creating, previewing, testing and following event announcement emails. {@link MailingSender} does the sending. */
@Service
class Mailings {

    private static final Logger log = LoggerFactory.getLogger(Mailings.class);
    static final int MAX_RECIPIENTS = 20_000;

    record Preview(int people, List<String> sample) {}

    /** What staff write for an email to contacts: subject, text, an optional flyer and an optional button. */
    record General(String subject, String message, UUID flyerId, String buttonLabel, String buttonUrl) {}

    record MailingView(UUID id, String subject, String audience, String status, Instant createdAt, String createdBy,
                       long total, long sent, long waiting, long failed, long skipped, List<String> failures) {}

    private final EventService events;
    private final TenantRepository tenants;
    private final Audience.Query audiences;
    private final MailingRepository mailings;
    private final MailingRecipientRepository recipients;
    private final Mailer mailer;
    private final Unsubscribes unsubscribes;
    private final com.sevadesk.contacts.ContactRepository contacts;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    Mailings(EventService events, TenantRepository tenants, Audience.Query audiences, MailingRepository mailings,
             MailingRecipientRepository recipients, Mailer mailer, Unsubscribes unsubscribes,
             com.sevadesk.contacts.ContactRepository contacts, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.contacts = contacts;
        this.jdbc = jdbc;
        this.events = events;
        this.tenants = tenants;
        this.audiences = audiences;
        this.mailings = mailings;
        this.recipients = recipients;
        this.mailer = mailer;
        this.unsubscribes = unsubscribes;
    }

    @Transactional(readOnly = true)
    Audience.Options options() {
        return audiences.options();
    }

    @Transactional(readOnly = true)
    Preview preview(Audience audience) {
        var people = audiences.people(audience);
        return new Preview(people.size(), people.stream().limit(5).map(Audience.Person::email).toList());
    }

    /** The email exactly as recipients will see it (with a sample greeting), for the admin's preview. */
    @Transactional(readOnly = true)
    EventEmail.Content render(UUID eventId, String message, String baseUrl) {
        var e = event(eventId);
        return EventEmail.render(e, temple(), TenantContext.require().zone(), baseUrl, clean(message), "Devotee",
                baseUrl + "/unsubscribe?preview");
    }

    /** Sends one copy straight away (not queued) so staff can check it in their own inbox. */
    @Transactional(readOnly = true)
    void sendTest(UUID eventId, String message, String to, String baseUrl) {
        if (!mailer.enabled()) throw bad("Email is not set up on the server yet, so nothing can be sent.");
        var e = event(eventId);
        // If the test goes to a contact, it carries their real unsubscribe link, so the whole flow can be tried;
        // otherwise the link opens a page explaining what it does in the real email.
        var contact = contacts.findFirstByEmailIgnoreCaseOrderByCreatedAtAsc(to.strip());
        String unsubscribe = contact.map(x -> unsubscribes.link(baseUrl, x.getId())).orElse(baseUrl + "/unsubscribe?preview");
        var c = EventEmail.render(e, temple(), TenantContext.require().zone(), baseUrl, clean(message),
                contact.map(x -> x.getFirstName()).orElse(null), unsubscribe);
        try {
            mailer.sendHtml(to, "[Test] " + c.subject(), c.text(), c.html(), Map.of(
                    "List-Unsubscribe", "<" + unsubscribe + ">", "List-Unsubscribe-Post", "List-Unsubscribe=One-Click"));
        } catch (Mailer.MailSendFailed ex) {
            throw bad("The test email could not be sent: " + ex.getMessage());
        }
    }

    /** Queues the email for everyone in the audience. The background sender works through the queue. */
    @Transactional
    MailingView start(UUID eventId, Audience audience, String message, String baseUrl, String staffEmail) {
        if (!mailer.enabled()) throw bad("Email is not set up on the server yet, so nothing can be sent.");
        var e = event(eventId);
        if (e.getStatus() != Event.Status.PUBLISHED) {
            throw bad("Publish the event first, so the links in the email open its page.");
        }
        if (audience.isEmpty()) throw bad("Choose who should receive the email.");
        var people = audiences.people(audience);
        if (people.isEmpty()) throw bad("Nobody in that group has agreed to receive email.");
        if (people.size() > MAX_RECIPIENTS) throw bad("That is more than " + MAX_RECIPIENTS + " people. Please choose a smaller group.");

        var m = mailings.save(new Mailing(e.getId(), EventEmail.subject(e, TenantContext.require().zone()), clean(message),
                audience.describe(), baseUrl, staffEmail));
        List<MailingRecipient> rows = new ArrayList<>(people.size());
        for (var p : people) rows.add(new MailingRecipient(m.getId(), p.contactId(), p.email(), p.firstName()));
        recipients.saveAll(rows);
        log.info("Event email for '{}' queued for {} people ({})", e.getTitle(), rows.size(), TenantContext.require().slug());
        return view(m);
    }

    @Transactional(readOnly = true)
    List<MailingView> history(UUID eventId) {
        return mailings.findByEventIdOrderByCreatedAtDesc(eventId).stream().map(this::view).toList();
    }

    /** Stops a mailing: everyone not yet emailed is skipped. Emails already sent can't be recalled. */
    @Transactional
    MailingView cancel(UUID mailingId) {
        var m = mailings.findById(mailingId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Mailing not found"));
        if (m.getStatus() == Mailing.Status.SENDING) {
            recipients.skipWaiting(m.getId());
            m.setStatus(Mailing.Status.CANCELLED);
        }
        return view(m);
    }

    // ---- emails to contacts (not about one event) -------------------------------------------------------------

    /** Stores a flyer image for an email to contacts. @return its id */
    @Transactional
    UUID saveFlyer(String contentType, byte[] data) {
        return jdbc.queryForObject("insert into mail_flyer (tenant_id, content_type, data) values (?, ?, ?) returning id",
                UUID.class, TenantContext.require().id(), contentType, data);
    }

    @Transactional(readOnly = true)
    java.util.Optional<Map.Entry<String, byte[]>> flyer(UUID id) {
        return jdbc.query("select content_type, data from mail_flyer where id = ?",
                rs -> rs.next() ? java.util.Optional.of(Map.entry(rs.getString(1), rs.getBytes(2))) : java.util.Optional.empty(), id);
    }

    static String flyerUrl(String baseUrl, UUID flyerId) {
        return flyerId == null ? null : baseUrl + "/mail/flyer/" + flyerId;
    }

    @Transactional(readOnly = true)
    EventEmail.Content renderGeneral(General g, String baseUrl) {
        General c = check(g);
        return GeneralEmail.render(temple(), c.subject(), c.message(), flyerUrl(baseUrl, c.flyerId()), c.buttonLabel(),
                c.buttonUrl(), "Devotee", baseUrl + "/unsubscribe?preview");
    }

    @Transactional(readOnly = true)
    void sendTestGeneral(General g, String to, String baseUrl) {
        if (!mailer.enabled()) throw bad("Email is not set up on the server yet, so nothing can be sent.");
        General c = check(g);
        var contact = contacts.findFirstByEmailIgnoreCaseOrderByCreatedAtAsc(to.strip());
        String unsubscribe = contact.map(x -> unsubscribes.link(baseUrl, x.getId())).orElse(baseUrl + "/unsubscribe?preview");
        var mail = GeneralEmail.render(temple(), c.subject(), c.message(), flyerUrl(baseUrl, c.flyerId()), c.buttonLabel(),
                c.buttonUrl(), contact.map(x -> x.getFirstName()).orElse(null), unsubscribe);
        try {
            mailer.sendHtml(to, "[Test] " + mail.subject(), mail.text(), mail.html(), Map.of(
                    "List-Unsubscribe", "<" + unsubscribe + ">", "List-Unsubscribe-Post", "List-Unsubscribe=One-Click"));
        } catch (Mailer.MailSendFailed ex) {
            throw bad("The test email could not be sent: " + ex.getMessage());
        }
    }

    @Transactional
    MailingView startGeneral(General g, Audience audience, String baseUrl, String staffEmail) {
        if (!mailer.enabled()) throw bad("Email is not set up on the server yet, so nothing can be sent.");
        General c = check(g);
        if (audience.isEmpty()) throw bad("Choose who should receive the email.");
        var people = audiences.people(audience);
        if (people.isEmpty()) throw bad("Nobody in that group has agreed to receive email.");
        if (people.size() > MAX_RECIPIENTS) throw bad("That is more than " + MAX_RECIPIENTS + " people. Please choose a smaller group.");
        var m = mailings.save(Mailing.general(c.subject(), c.message(), audience.describe(), baseUrl, staffEmail,
                c.flyerId(), c.buttonLabel(), c.buttonUrl()));
        List<MailingRecipient> rows = new ArrayList<>(people.size());
        for (var p : people) rows.add(new MailingRecipient(m.getId(), p.contactId(), p.email(), p.firstName()));
        recipients.saveAll(rows);
        log.info("Email '{}' to contacts queued for {} people ({})", c.subject(), rows.size(), TenantContext.require().slug());
        return view(m);
    }

    @Transactional(readOnly = true)
    List<MailingView> generalHistory() {
        return mailings.findTop30ByEventIdIsNullOrderByCreatedAtDesc().stream().map(this::view).toList();
    }

    /** Checks and tidies what staff wrote. */
    private General check(General g) {
        String subject = g.subject() == null ? "" : g.subject().strip();
        if (subject.isEmpty()) throw bad("Write a subject for the email.");
        String message = g.message() == null || g.message().isBlank() ? null : g.message().strip();
        if (message == null && g.flyerId() == null) throw bad("Write the email's text or add a flyer.");
        String label = g.buttonLabel() == null || g.buttonLabel().isBlank() ? null : g.buttonLabel().strip();
        String url = g.buttonUrl() == null || g.buttonUrl().isBlank() ? null : g.buttonUrl().strip();
        if ((label == null) != (url == null)) throw bad("A button needs both its words and the web address it opens.");
        if (url != null && !url.matches("(?i)https?://\\S+")) throw bad("The button's web address must start with https:// (or http://).");
        if (g.flyerId() != null && flyer(g.flyerId()).isEmpty()) throw bad("That flyer wasn't found; please upload it again.");
        return new General(subject, message, g.flyerId(), label, url);
    }

    String unsubscribeLink(String baseUrl, UUID contactId) {
        return unsubscribes.link(baseUrl, contactId);
    }

    private MailingView view(Mailing m) {
        UUID id = m.getId();
        var failures = recipients.findTop20ByMailingIdAndStatusOrderByEmail(id, MailingRecipient.Status.FAILED)
                .stream().map(MailingRecipient::getEmail).toList();
        return new MailingView(id, m.getSubject(), m.getAudience(), m.getStatus().name(), m.getCreatedAt(), m.getCreatedBy(),
                recipients.countByMailingId(id),
                recipients.countByMailingIdAndStatus(id, MailingRecipient.Status.SENT),
                recipients.countByMailingIdAndStatus(id, MailingRecipient.Status.PENDING),
                recipients.countByMailingIdAndStatus(id, MailingRecipient.Status.FAILED),
                recipients.countByMailingIdAndStatus(id, MailingRecipient.Status.SKIPPED), failures);
    }

    private Event event(UUID id) {
        return events.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Event not found"));
    }

    Tenant temple() {
        return tenants.findById(TenantContext.require().id()).orElseThrow();
    }

    private static String clean(String message) {
        if (message == null || message.isBlank()) return null;
        String m = message.strip();
        return m.length() > 3000 ? m.substring(0, 3000) : m;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
