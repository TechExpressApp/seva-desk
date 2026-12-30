package com.sevadesk.platform;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Password rules, temporary passwords and one-time links: "set your password" for staff, "reset your password" for
 * everyone, and "confirm your email" for devotees who signed up in the app.
 */
@Service
class Passwords {

    private static final Logger log = LoggerFactory.getLogger(Passwords.class);

    static final int MIN_LENGTH = 12;                 // staff
    static final int MIN_LENGTH_DEVOTEE = 8;          // app accounts: own data only
    static final Duration VERIFY_LINK_VALID = Duration.ofHours(24);
    /** Where the app lives on the temple's address (sign-in, links in emails). */
    static final String APP_PATH = "/app";
    static final Duration RESET_LINK_VALID = Duration.ofHours(1);
    static final Duration INVITE_LINK_VALID = Duration.ofHours(24);
    static final int MAX_LINKS_PER_HOUR = 3;

    // No 0/O, 1/l/I so temporary passwords can be read out over the phone
    private static final String ALPHABET = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    /** What happened when a password was (re)issued: a link was emailed, or here is a temporary password. */
    record Issued(boolean emailSent, String temporaryPassword) {}

    private final AppUserRepository users;
    private final PasswordTokenRepository tokens;
    private final PasswordEncoder encoder;
    private final Mailer mailer;

    Passwords(AppUserRepository users, PasswordTokenRepository tokens, PasswordEncoder encoder, Mailer mailer) {
        this.users = users;
        this.tokens = tokens;
        this.encoder = encoder;
        this.mailer = mailer;
    }

    /** @return a problem with a staff password, or null if it's acceptable */
    static String problemWith(String password, String email) {
        return problemWith(password, email, MIN_LENGTH);
    }

    /** The rules for this user: staff need longer passwords than devotees. */
    static String problemWith(String password, AppUser user) {
        return problemWith(password, user.getEmail(), user.isStaff() ? MIN_LENGTH : MIN_LENGTH_DEVOTEE);
    }

    static String problemWith(String password, String email, int minLength) {
        if (password == null || password.length() < minLength) return "Use at least " + minLength + " characters.";
        if (password.length() > 128) return "Use at most 128 characters.";
        if (email != null && password.equalsIgnoreCase(email)) return "Don't use your email address as your password.";
        if (password.chars().distinct().count() < 5) return "Choose a less repetitive password.";
        return null;
    }

    String encode(String password) {
        return encoder.encode(password);
    }

    private volatile String dummyHash;

    /**
     * Spends the same time as checking a real password, for sign-ins with an unknown email, so the response time
     * doesn't tell an attacker which emails have accounts.
     */
    void matchNothing(String raw) {
        if (dummyHash == null) dummyHash = encoder.encode(java.util.UUID.randomUUID().toString());
        encoder.matches(raw == null ? "" : raw, dummyHash);
    }

    boolean matches(String raw, String hash) {
        return encoder.matches(raw, hash);
    }

    /**
     * Gives a user a way to set their password: an emailed link if email is set up, otherwise a temporary
     * password (shown once to the admin) that must be changed at the next sign-in.
     */
    @Transactional
    Issued issue(AppUser user, PasswordToken.Purpose purpose, String templeName, String baseUrl) {
        if (mailer.enabled()) {
            sendLink(user, purpose, templeName, baseUrl);
            return new Issued(true, null);
        }
        String temporary = temporaryPassword();
        user.changePassword(encoder.encode(temporary), true);
        tokens.expireAllFor(user.getId(), Instant.now());
        return new Issued(false, temporary);
    }

    /** "Forgot password": emails a 1-hour link. Silent when the email is unknown, inactive or asked too often. */
    @Transactional
    void forgot(String email, String templeName, String baseUrl) {
        if (email == null || email.isBlank()) return;
        var user = users.findByEmailIgnoreCase(email.strip()).filter(AppUser::isActive);
        if (user.isEmpty()) return;
        if (tokens.countByUserIdAndCreatedAtAfter(user.get().getId(), Instant.now().minus(Duration.ofHours(1)))
                >= MAX_LINKS_PER_HOUR) {
            log.warn("Too many password reset requests for a user of {}; ignoring", TenantContext.require().slug());
            return;
        }
        sendLink(user.get(), PasswordToken.Purpose.RESET, templeName, baseUrl);
    }

    /**
     * App sign-up. A new address gets a devotee account and a "confirm your email" link. An address that already has an
     * account is never changed here: an unconfirmed one gets a fresh confirmation link, a confirmed one a note with a
     * password reset link. The caller answers the same way in every case, so sign-up never reveals who has an account.
     * @return a problem with the details given, or null
     */
    @Transactional
    String signUp(String firstName, String lastName, String email, String password, String templeName, String baseUrl) {
        String mail = normalizeEmail(email);
        String first = firstName == null ? "" : firstName.strip();
        String last = lastName == null ? "" : lastName.strip();
        if (first.isEmpty() || first.length() > 60 || last.length() > 60) return "Please enter your first and last name.";
        if (mail == null || mail.length() > 200 || !mail.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            return "Please enter a valid email address.";
        }
        String problem = problemWith(password, mail, MIN_LENGTH_DEVOTEE);
        if (problem != null) return problem;

        var existing = users.findByEmailIgnoreCase(mail).orElse(null);
        if (existing == null) {
            String name = last.isEmpty() ? first : first + " " + last;
            var user = users.save(AppUser.devotee(mail, encoder.encode(password), name));
            sendLink(user, PasswordToken.Purpose.VERIFY, templeName, baseUrl);
            log.info("New app sign-up for {}", TenantContext.require().slug());
        } else if (tooManyLinks(existing)) {
            log.warn("Too many sign-up emails for an existing user of {}; ignoring", TenantContext.require().slug());
        } else if (!existing.isEmailVerified()) {
            // Not confirmed yet: whoever signs up now chooses the password (an earlier sign-up by someone else who
            // typed this email can't keep theirs), and the new link replaces the older ones.
            existing.changePassword(encoder.encode(password), false);
            existing.setDisplayName(last.isEmpty() ? first : first + " " + last);
            users.save(existing);
            sendLink(existing, PasswordToken.Purpose.VERIFY, templeName, baseUrl);
        } else if (existing.isActive()) {
            sendLink(existing, PasswordToken.Purpose.RESET, templeName, baseUrl);   // "you already have an account"
        }
        return null;
    }

    /** The password given when confirming an email doesn't match the one chosen at sign-up. */
    static class WrongPassword extends RuntimeException {}

    /**
     * Uses a "confirm your email" link. The person must also type the password they chose at sign-up, so a link
     * can't confirm an account someone else set up with this email.
     * @return the confirmed user, or empty if the link is unusable
     * @throws WrongPassword if the link is fine but the password isn't (the link stays usable)
     */
    @Transactional(noRollbackFor = WrongPassword.class)
    java.util.Optional<AppUser> verify(String rawToken, String password) {
        var token = rawToken == null ? null : tokens.findByTokenHash(sha256(rawToken)).orElse(null);
        if (token == null || !token.usable() || token.getPurpose() != PasswordToken.Purpose.VERIFY) return java.util.Optional.empty();
        var user = users.findById(token.getUserId()).filter(AppUser::isActive).orElse(null);
        if (user == null) return java.util.Optional.empty();
        if (password == null || !encoder.matches(password, user.getPasswordHash())) throw new WrongPassword();
        user.markEmailVerified();
        token.markUsed();
        log.info("Email confirmed for an app user of {}", TenantContext.require().slug());
        return java.util.Optional.of(user);
    }

    /**
     * At sign-in with a correct password but an unconfirmed email: send a fresh link (not too often). Saved in its own
     * transaction, because the sign-in then fails and must not undo the link that was just emailed.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    void resendVerification(AppUser user, String templeName, String baseUrl) {
        if (!tooManyLinks(user)) sendLink(user, PasswordToken.Purpose.VERIFY, templeName, baseUrl);
    }

    /** Removes an app login and its links. Contacts, donations and registrations stay with the temple. */
    @Transactional
    void deleteAccount(AppUser user) {
        tokens.deleteAllByUserId(user.getId());
        users.delete(user);
        log.info("An app user of {} deleted their account", TenantContext.require().slug());
    }

    private boolean tooManyLinks(AppUser user) {
        return tokens.countByUserIdAndCreatedAtAfter(user.getId(), Instant.now().minus(Duration.ofHours(1))) >= MAX_LINKS_PER_HOUR;
    }

    /** Uses a one-time link to set a new password. @return a problem, or null on success */
    @Transactional
    String reset(String rawToken, String newPassword) {
        var token = rawToken == null ? null : tokens.findByTokenHash(sha256(rawToken)).orElse(null);
        if (token == null || !token.usable()) return "This link has expired or was already used. Please ask for a new one.";
        var user = users.findById(token.getUserId()).filter(AppUser::isActive).orElse(null);
        if (user == null) return "This link has expired or was already used. Please ask for a new one.";
        String problem = problemWith(newPassword, user);
        if (problem != null) return problem;
        user.changePassword(encoder.encode(newPassword), false);
        user.markEmailVerified();                       // the link reached their inbox
        tokens.expireAllFor(user.getId(), Instant.now());
        token.markUsed();
        log.info("Password set via {} link for a user of {}", token.getPurpose(), TenantContext.require().slug());
        return null;
    }

    private void sendLink(AppUser user, PasswordToken.Purpose purpose, String templeName, String baseUrl) {
        tokens.expireAllFor(user.getId(), Instant.now());
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Duration valid = switch (purpose) {
            case INVITE -> INVITE_LINK_VALID;
            case VERIFY -> VERIFY_LINK_VALID;
            case RESET -> RESET_LINK_VALID;
        };
        tokens.save(new PasswordToken(user.getId(), sha256(raw), purpose, Instant.now().plus(valid)));

        if (purpose == PasswordToken.Purpose.VERIFY) {
            mailer.send(user.getEmail(), "Confirm your email for the " + templeName + " app", """
                    Hare Krishna %s,

                    Thank you for signing up for the %s app.
                    Please confirm your email address here (the link works once, for 24 hours):
                    %s

                    If you didn't sign up, ignore this email and no account will be created.
                    """.formatted(user.getDisplayName(), templeName, baseUrl + APP_PATH + "/verify-email?token=" + raw));
            return;
        }
        String link = baseUrl + APP_PATH + "/reset-password?token=" + raw;
        String subject = purpose == PasswordToken.Purpose.INVITE
                ? "Your " + templeName + " SevaDesk login"
                : "Reset your " + templeName + " SevaDesk password";
        String body = purpose == PasswordToken.Purpose.INVITE
                ? """
                  Hare Krishna %s,

                  An account has been created for you in SevaDesk, %s's administration system.
                  Sign-in email: %s

                  Choose your password here (the link works once, for 24 hours):
                  %s

                  """.formatted(user.getDisplayName(), templeName, user.getEmail(), link)
                : """
                  Hare Krishna %s,

                  Someone (hopefully you) asked to reset your %s app password.
                  Choose a new password here (the link works once, for 1 hour):
                  %s

                  If you didn't ask for this, ignore this email; your password stays the same.
                  """.formatted(user.getDisplayName(), templeName, link);
        mailer.send(user.getEmail(), subject, body);
    }

    static String temporaryPassword() {
        var sb = new StringBuilder();
        for (int i = 0; i < 14; i++) {
            if (i == 4 || i == 9) sb.append('-');
            sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }

    static String sha256(String value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String normalizeEmail(String email) {
        return email == null ? null : email.strip().toLowerCase(Locale.ROOT);
    }
}
