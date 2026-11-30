package com.sevadesk.mailings;

import com.sevadesk.platform.TenantScopedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.util.UUID;

/** One announcement email for an event, sent to a chosen audience. Recipients are queued and sent in the background. */
@Entity
@Table(name = "event_mailing")
class Mailing extends TenantScopedEntity {

    enum Status { SENDING, DONE, CANCELLED }

    @Column(name = "event_id") private UUID eventId;
    private String subject;
    private String message;
    private String audience;
    @Enumerated(EnumType.STRING) private Status status = Status.SENDING;
    @Column(name = "base_url") private String baseUrl;
    @Column(name = "created_by") private String createdBy;

    protected Mailing() {}

    Mailing(UUID eventId, String subject, String message, String audience, String baseUrl, String createdBy) {
        this.eventId = eventId;
        this.subject = subject;
        this.message = message;
        this.audience = audience;
        this.baseUrl = baseUrl;
        this.createdBy = createdBy;
    }

    UUID getEventId() { return eventId; }
    String getSubject() { return subject; }
    String getMessage() { return message; }
    String getAudience() { return audience; }
    Status getStatus() { return status; }
    void setStatus(Status v) { status = v; }
    String getBaseUrl() { return baseUrl; }
    String getCreatedBy() { return createdBy; }
}
