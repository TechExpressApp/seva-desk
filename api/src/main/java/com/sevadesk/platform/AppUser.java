package com.sevadesk.platform;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/**
 * A login for one temple. Staff have one or more {@link Role}s, which open the admin areas. A devotee (signed up in the
 * app) has no roles: they see only their own donations, registrations and profile, matched by their confirmed email.
 */
@Entity
@Table(name = "app_user")
public class AppUser extends TenantScopedEntity {

    private String email;
    @Column(name = "password_hash")
    private String passwordHash;
    @Column(name = "display_name")
    private String displayName;
    private String roles;
    private boolean active = true;
    @Column(name = "must_change_password")
    private boolean mustChangePassword;
    /** Sign-in tokens carry this number; changing it signs the user out everywhere. */
    @Column(name = "token_version")
    private int tokenVersion;
    @Column(name = "last_login_at")
    private Instant lastLoginAt;
    /** Devotees confirm their address with an emailed link before they can sign in; staff are invited by email. */
    @Column(name = "email_verified")
    private boolean emailVerified = true;

    protected AppUser() {}

    public AppUser(String email, String passwordHash, String displayName, List<String> roles) {
        this.email = email.strip().toLowerCase();
        this.passwordHash = passwordHash;
        this.displayName = displayName;
        this.roles = String.join(",", roles);
    }

    /** A devotee who signed up in the app: no roles, and the email still to be confirmed. */
    public static AppUser devotee(String email, String passwordHash, String displayName) {
        var u = new AppUser(email, passwordHash, displayName, List.of());
        u.emailVerified = false;
        return u;
    }

    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public String getDisplayName() { return displayName; }
    public List<String> getRoles() {
        return roles == null || roles.isBlank() ? List.of() : Arrays.stream(roles.split(",")).map(String::trim).toList();
    }
    public boolean isActive() { return active; }
    public boolean isMustChangePassword() { return mustChangePassword; }
    public int getTokenVersion() { return tokenVersion; }
    public Instant getLastLoginAt() { return lastLoginAt; }
    public boolean isEmailVerified() { return emailVerified; }
    /** Staff have at least one role; devotees have none. */
    public boolean isStaff() { return !getRoles().isEmpty(); }

    public void markEmailVerified() { emailVerified = true; }

    public void setDisplayName(String displayName) { this.displayName = displayName; }

    /** New roles take effect immediately: existing sign-ins are ended so the next one carries the new access. */
    public void setRoles(Collection<String> newRoles) {
        String joined = String.join(",", newRoles);
        if (!joined.equals(roles)) {
            roles = joined;
            tokenVersion++;
        }
    }

    public void setActive(boolean active) {
        if (this.active != active) {
            this.active = active;
            tokenVersion++;
        }
    }

    /** Sets a new password and signs the user out of every other session. */
    public void changePassword(String newHash, boolean mustChangeAtNextLogin) {
        passwordHash = newHash;
        mustChangePassword = mustChangeAtNextLogin;
        tokenVersion++;
    }

    public void recordLogin() {
        lastLoginAt = Instant.now();
    }
}
