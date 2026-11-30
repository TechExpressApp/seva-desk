package com.sevadesk.mailings;

import com.sevadesk.platform.TenantScopedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** One person on a mailing: waiting, sent, failed (with the mail server's reason) or skipped (no longer agreed). */
@Entity
@Table(name = "event_mailing_recipient")
class MailingRecipient extends TenantScopedEntity {

    enum Status { PENDING, SENT, FAILED, SKIPPED }

    @Column(name = "mailing_id") private UUID mailingId;
    @Column(name = "contact_id") private UUID contactId;
    private String email;
    @Column(name = "first_name") private String firstName;
    @Enumerated(EnumType.STRING) private Status status = Status.PENDING;
    private String error;
    @Column(name = "sent_at") private Instant sentAt;

    protected MailingRecipient() {}

    MailingRecipient(UUID mailingId, UUID contactId, String email, String firstName) {
        this.mailingId = mailingId;
        this.contactId = contactId;
        this.email = email;
        this.firstName = firstName;
    }

    UUID getMailingId() { return mailingId; }
    UUID getContactId() { return contactId; }
    String getEmail() { return email; }
    String getFirstName() { return firstName; }
    Status getStatus() { return status; }

    void sent() {
        status = Status.SENT;
        sentAt = Instant.now();
        error = null;
    }

    void failed(String reason) {
        status = Status.FAILED;
        error = reason == null ? "Not accepted by the mail server" : reason.length() > 500 ? reason.substring(0, 500) : reason;
    }

    void skipped(String reason) {
        status = Status.SKIPPED;
        error = reason;
    }
}
