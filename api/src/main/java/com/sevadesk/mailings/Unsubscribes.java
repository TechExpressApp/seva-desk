package com.sevadesk.mailings;

import com.sevadesk.contacts.ContactRepository;
import com.sevadesk.platform.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/**
 * Each announcement email carries a personal unsubscribe link: the contact's id plus a signature, so nobody can
 * unsubscribe someone else by guessing. Unsubscribing turns "OK to email" off on the contact.
 */
@Service
public class Unsubscribes {

    private static final Logger log = LoggerFactory.getLogger(Unsubscribes.class);

    private final ContactRepository contacts;
    private final byte[] key;

    Unsubscribes(ContactRepository contacts, @Value("${sevadesk.jwt.secret}") String secret) {
        this.contacts = contacts;
        this.key = hmac(secret.getBytes(StandardCharsets.UTF_8), "sevadesk email unsubscribe");
    }

    String link(String baseUrl, UUID contactId) {
        return baseUrl + "/unsubscribe?c=" + contactId + "&t=" + token(contactId);
    }

    /** @return the contact's email if the link is genuine (for the confirmation page) */
    @Transactional(readOnly = true)
    public Optional<String> emailFor(String contactId, String token) {
        return valid(contactId, token).flatMap(contacts::findById).map(c -> c.getEmail() == null ? "" : c.getEmail());
    }

    /** Turns "OK to email" off. @return false if the link is not genuine */
    @Transactional
    public boolean unsubscribe(String contactId, String token) {
        var id = valid(contactId, token);
        if (id.isEmpty()) return false;
        contacts.findById(id.get()).ifPresent(c -> {
            if (c.isConsentEmail()) {
                c.setConsentEmail(false);
                log.info("Contact {} unsubscribed from emails ({})", c.getId(), TenantContext.require().slug());
            }
        });
        return true;
    }

    private Optional<UUID> valid(String contactId, String token) {
        if (contactId == null || token == null) return Optional.empty();
        UUID id;
        try {
            id = UUID.fromString(contactId.strip());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        boolean ok = MessageDigest.isEqual(token(id).getBytes(StandardCharsets.UTF_8), token.strip().getBytes(StandardCharsets.UTF_8));
        return ok ? Optional.of(id) : Optional.empty();
    }

    private String token(UUID contactId) {
        byte[] sig = hmac(key, TenantContext.require().id() + "|" + contactId);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sig).substring(0, 32);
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
