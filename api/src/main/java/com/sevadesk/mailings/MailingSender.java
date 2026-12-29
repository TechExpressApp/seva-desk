package com.sevadesk.mailings;

import com.sevadesk.contacts.ContactRepository;
import com.sevadesk.events.EventService;
import com.sevadesk.platform.Mailer;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Works through queued event emails at a gentle pace: one email every few seconds per temple, and at most
 * {@code sevadesk.mail.daily-limit} (default 400) in any 24 hours, because the Gmail account allows about 500 a day.
 * When the limit is reached, sending simply continues once the 24-hour window has room again. If the mail server
 * says the daily quota is used up, sending pauses for an hour. Queued emails survive restarts.
 */
@Component
class MailingSender {

    private static final Logger log = LoggerFactory.getLogger(MailingSender.class);
    private static final Duration QUOTA_PAUSE = Duration.ofHours(1);

    private final TenantRepository tenants;
    private final MailingRepository mailings;
    private final MailingRecipientRepository recipients;
    private final ContactRepository contacts;
    private final EventService events;
    private final Mailings service;
    private final Mailer mailer;
    private final TransactionTemplate tx;
    private final int dailyLimit;
    private final Map<UUID, Instant> pausedUntil = new ConcurrentHashMap<>();

    MailingSender(TenantRepository tenants, MailingRepository mailings, MailingRecipientRepository recipients,
                  ContactRepository contacts, EventService events, Mailings service, Mailer mailer,
                  TransactionTemplate tx, @Value("${sevadesk.mail.daily-limit:400}") int dailyLimit) {
        this.tenants = tenants;
        this.mailings = mailings;
        this.recipients = recipients;
        this.contacts = contacts;
        this.events = events;
        this.service = service;
        this.mailer = mailer;
        this.tx = tx;
        this.dailyLimit = dailyLimit;
    }

    @Scheduled(fixedDelayString = "${sevadesk.mail.send-every:PT6S}", initialDelayString = "PT30S")
    void tick() {
        if (!mailer.enabled()) return;
        for (var t : tenants.findAll()) {
            if (!t.isActive()) continue;
            Instant paused = pausedUntil.get(t.getId());
            if (paused != null && Instant.now().isBefore(paused)) continue;
            try {
                TenantContext.runAs(t.toRef(), this::sendOne);
            } catch (RuntimeException e) {
                log.error("Event email sending failed for {}: {}", t.getSlug(), e.getMessage());
            }
        }
    }

    /** Sends the next waiting email for the current temple, if the daily limit allows. @return true if one was handled */
    boolean sendOne() {
        Boolean handled = tx.execute(status -> {
            if (recipients.countByStatusAndSentAtAfter(MailingRecipient.Status.SENT, Instant.now().minus(Duration.ofHours(24)))
                    >= dailyLimit) return false;
            var next = recipients.nextToSend(PageRequest.of(0, 1));
            if (next.isEmpty()) return false;
            MailingRecipient r = next.getFirst();
            var mailing = mailings.findById(r.getMailingId()).orElseThrow();
            var contact = r.getContactId() == null ? null : contacts.findById(r.getContactId()).orElse(null);
            var event = mailing.getEventId() == null ? null : events.find(mailing.getEventId()).orElse(null);
            if (contact == null || !contact.isConsentEmail() || contact.getEmail() == null
                    || !contact.getEmail().strip().equalsIgnoreCase(r.getEmail())) {
                r.skipped("No longer agreed to email, or the email address changed");
            } else if (event == null && mailing.getEventId() != null) {
                r.skipped("The event was deleted");
            } else {
                String unsubscribe = service.unsubscribeLink(mailing.getBaseUrl(), contact.getId());
                var c = event == null
                        ? GeneralEmail.render(service.temple(), mailing.getSubject(), mailing.getMessage(),
                                Mailings.flyerUrl(mailing.getBaseUrl(), mailing.getFlyerId()), mailing.getButtonLabel(),
                                mailing.getButtonUrl(), r.getFirstName(), unsubscribe)
                        : EventEmail.render(event, service.temple(), TenantContext.require().zone(), mailing.getBaseUrl(),
                                mailing.getMessage(), r.getFirstName(), unsubscribe);
                try {
                    mailer.sendHtml(r.getEmail(), c.subject(), c.text(), c.html(), Map.of(
                            "List-Unsubscribe", "<" + unsubscribe + ">",
                            "List-Unsubscribe-Post", "List-Unsubscribe=One-Click"));
                    r.sent();
                } catch (Mailer.MailSendFailed e) {
                    if (quotaReached(e.getMessage())) {
                        pausedUntil.put(TenantContext.require().id(), Instant.now().plus(QUOTA_PAUSE));
                        log.warn("Mail server daily limit reached for {}; pausing event emails for an hour",
                                TenantContext.require().slug());
                        status.setRollbackOnly();          // leave this person waiting
                        return false;
                    }
                    r.failed(e.getMessage());
                    log.warn("Event email to a contact failed: {}", e.getMessage());
                }
            }
            if (recipients.countByMailingIdAndStatus(mailing.getId(), MailingRecipient.Status.PENDING) == 0
                    && mailing.getStatus() == Mailing.Status.SENDING) {
                mailing.setStatus(Mailing.Status.DONE);
                log.info("Event email '{}' finished", mailing.getSubject());
            }
            return true;
        });
        return Boolean.TRUE.equals(handled);
    }

    /** Gmail's answers when the account's daily sending limit is used up. */
    static boolean quotaReached(String reason) {
        if (reason == null) return false;
        String r = reason.toLowerCase(Locale.ROOT);
        return r.contains("daily user sending limit") || r.contains("5.4.5") || r.contains("quota")
                || r.contains("rate limit") || r.contains("too many");
    }
}
