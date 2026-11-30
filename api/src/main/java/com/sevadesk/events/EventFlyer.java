package com.sevadesk.events;

import com.sevadesk.platform.TenantContext;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.UUID;

/** An event's flyer image, kept in the database (and so in the backups). One per event. */
@Entity
@Table(name = "event_flyer")
class EventFlyer {

    @Id
    @Column(name = "event_id") private UUID eventId;
    @Column(name = "tenant_id", nullable = false, updatable = false) private UUID tenantId;
    @Column(name = "content_type") private String contentType;
    private byte[] data;
    @Column(name = "created_at", updatable = false) private Instant createdAt;
    @Column(name = "updated_at") private Instant updatedAt;

    protected EventFlyer() {}

    EventFlyer(UUID eventId) {
        this.eventId = eventId;
    }

    @PrePersist
    void onCreate() {
        if (tenantId == null) tenantId = TenantContext.require().id();
        createdAt = updatedAt = Instant.now();
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    String getContentType() { return contentType; }
    byte[] getData() { return data; }

    void replace(String contentType, byte[] data) {
        this.contentType = contentType;
        this.data = data;
    }
}

interface EventFlyerRepository extends JpaRepository<EventFlyer, UUID> {}
