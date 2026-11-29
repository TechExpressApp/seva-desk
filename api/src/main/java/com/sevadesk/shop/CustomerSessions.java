package com.sevadesk.shop;

import com.sevadesk.platform.TenantContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/**
 * The gift shop customer's signed-in session: a signed cookie value holding the temple, the email and an expiry.
 * Separate from staff sign-in: it only opens the customer's own orders on the public website, never the admin API.
 */
@Component
public class CustomerSessions {

    public static final String COOKIE = "SD_SHOP";
    public static final Duration TTL = Duration.ofDays(30);

    private final byte[] key;

    CustomerSessions(@Value("${sevadesk.jwt.secret}") String secret) {
        // A key of its own, derived from the app secret, so these values can never pass as staff tokens.
        this.key = hmac(secret.getBytes(StandardCharsets.UTF_8), "sevadesk gift shop customer session");
    }

    public String create(String email) {
        long expires = Instant.now().plus(TTL).getEpochSecond();
        String body = TenantContext.require().id() + "|" + email.toLowerCase() + "|" + expires;
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(body.getBytes(StandardCharsets.UTF_8));
        return encoded + "." + sign(encoded);
    }

    /** @return the signed-in email, if the value is genuine, unexpired and for this temple */
    public Optional<String> email(String value) {
        if (value == null) return Optional.empty();
        int dot = value.lastIndexOf('.');
        if (dot <= 0) return Optional.empty();
        String encoded = value.substring(0, dot);
        if (!MessageDigest.isEqual(sign(encoded).getBytes(StandardCharsets.UTF_8),
                value.substring(dot + 1).getBytes(StandardCharsets.UTF_8))) return Optional.empty();
        String[] parts;
        try {
            parts = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8).split("\\|");
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        if (parts.length != 3 || !parts[0].equals(String.valueOf(TenantContext.require().id()))) return Optional.empty();
        try {
            if (Instant.now().getEpochSecond() > Long.parseLong(parts[2])) return Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        return Optional.of(parts[1]);
    }

    private String sign(String encoded) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(key, encoded));
    }

    private static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
