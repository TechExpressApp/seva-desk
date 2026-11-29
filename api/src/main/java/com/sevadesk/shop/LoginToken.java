package com.sevadesk.shop;

import com.sevadesk.platform.TenantScopedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.Instant;

/** A one-time "sign in to see your orders" link for a gift shop customer. Only the token's hash is stored. */
@Entity
@Table(name = "shop_login_token")
class LoginToken extends TenantScopedEntity {

    private String email;
    @Column(name = "token_hash") private String tokenHash;
    @Column(name = "expires_at") private Instant expiresAt;
    @Column(name = "used_at") private Instant usedAt;

    protected LoginToken() {}

    LoginToken(String email, String tokenHash, Instant expiresAt) {
        this.email = email;
        this.tokenHash = tokenHash;
        this.expiresAt = expiresAt;
    }

    String getEmail() { return email; }

    boolean usable() {
        return usedAt == null && Instant.now().isBefore(expiresAt);
    }

    void markUsed() {
        usedAt = Instant.now();
    }
}
