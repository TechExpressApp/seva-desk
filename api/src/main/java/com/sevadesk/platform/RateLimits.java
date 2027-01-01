package com.sevadesk.platform;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Guards against floods and password guessing: counts recent attempts per key (an email address or an internet
 * address) in a named bucket. Counted in memory, so a restart starts the counts again; that is fine for a guard.
 *
 * <ul>
 *   <li>Sign-in: an account is locked for 15 minutes after {@code login-failures-per-account} wrong passwords, and an
 *       internet address after {@code login-failures-per-address} (someone trying many accounts).</li>
 *   <li>Public forms (bookings, registration, donations, sign-up, password reset): each internet address may send
 *       {@code public-forms-per-address} an hour.</li>
 * </ul>
 */
@Component
public class RateLimits {

    public static final Duration LOGIN_WINDOW = Duration.ofMinutes(15);
    public static final Duration FORM_WINDOW = Duration.ofHours(1);
    public static final String TOO_MANY = "Too many attempts. Please wait a while and try again.";

    private final Clock clock;
    private final int loginFailuresPerAccount;
    private final int loginFailuresPerAddress;
    private final int publicFormsPerAddress;
    private final Map<String, ArrayDeque<Instant>> hits = new ConcurrentHashMap<>();

    @Autowired
    RateLimits(@Value("${sevadesk.limits.login-failures-per-account:5}") int loginFailuresPerAccount,
               @Value("${sevadesk.limits.login-failures-per-address:30}") int loginFailuresPerAddress,
               @Value("${sevadesk.limits.public-forms-per-address:300}") int publicFormsPerAddress) {
        this(loginFailuresPerAccount, loginFailuresPerAddress, publicFormsPerAddress, Clock.systemUTC());
    }

    public RateLimits(int loginFailuresPerAccount, int loginFailuresPerAddress, int publicFormsPerAddress, Clock clock) {
        this.loginFailuresPerAccount = loginFailuresPerAccount;
        this.loginFailuresPerAddress = loginFailuresPerAddress;
        this.publicFormsPerAddress = publicFormsPerAddress;
        this.clock = clock;
    }

    // ---- sign-in ----

    /** Throws 429 if this account or this address has had too many wrong passwords lately. */
    public void checkLogin(String email, String address) {
        if (count("login-account", norm(email), LOGIN_WINDOW) >= loginFailuresPerAccount
                || count("login-address", address, LOGIN_WINDOW) >= loginFailuresPerAddress) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Too many wrong passwords. Please wait 15 minutes and try again, or reset your password.");
        }
    }

    public void loginFailed(String email, String address) {
        add("login-account", norm(email));
        add("login-address", address);
    }

    public void loginSucceeded(String email) {
        hits.remove("login-account|" + norm(email));
    }

    // ---- public forms ----

    /** Counts one public form sent from this address; throws 429 when the address has sent too many this hour. */
    public void publicForm(String address) {
        if (!take("form", address, publicFormsPerAddress, FORM_WINDOW)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, TOO_MANY);
        }
    }

    // ---- general ----

    /** Counts an attempt if fewer than max were made in the window; false (and not counted) otherwise. */
    public synchronized boolean take(String bucket, String key, int max, Duration window) {
        if (count(bucket, key, window) >= max) return false;
        add(bucket, key);
        return true;
    }

    synchronized int count(String bucket, String key, Duration window) {
        var q = hits.get(bucket + "|" + key);
        if (q == null) return 0;
        Instant since = clock.instant().minus(window);
        while (!q.isEmpty() && q.peekFirst().isBefore(since)) q.pollFirst();
        return q.size();
    }

    synchronized void add(String bucket, String key) {
        if (hits.size() > 20_000) {                       // forget old entries rather than grow without end
            Instant dayAgo = clock.instant().minus(Duration.ofDays(1));
            hits.values().removeIf(q -> q.isEmpty() || q.peekLast().isBefore(dayAgo));
        }
        hits.computeIfAbsent(bucket + "|" + key, k -> new ArrayDeque<>()).addLast(clock.instant());
    }

    private static String norm(String email) {
        return email == null ? "" : email.strip().toLowerCase(java.util.Locale.ROOT);
    }
}
