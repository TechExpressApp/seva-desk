package com.sevadesk.shop;

import com.sevadesk.platform.TenantContext;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** A product's photo, kept in the database (and so in the backups). One per product. */
@Entity
@Table(name = "shop_product_image")
class ProductPhoto {

    @Id
    @Column(name = "product_id") private UUID productId;
    @Column(name = "tenant_id", nullable = false, updatable = false) private UUID tenantId;
    @Column(name = "content_type") private String contentType;
    private byte[] data;
    @Column(name = "created_at", updatable = false) private Instant createdAt;
    @Column(name = "updated_at") private Instant updatedAt;

    protected ProductPhoto() {}

    ProductPhoto(UUID productId) {
        this.productId = productId;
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
