package com.sevadesk.mailings;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** A flyer in an email to contacts, opened by email apps (public: anyone with the email can see it). */
@RestController
class MailFlyerController {

    private final Mailings mailings;

    MailFlyerController(Mailings mailings) {
        this.mailings = mailings;
    }

    @GetMapping("/mail/flyer/{id}")
    ResponseEntity<byte[]> flyer(@PathVariable UUID id) {
        return mailings.flyer(id)
                .map(f -> ResponseEntity.ok().contentType(MediaType.parseMediaType(f.getKey()))
                        .cacheControl(CacheControl.maxAge(365, TimeUnit.DAYS).cachePublic().immutable())
                        .header("X-Content-Type-Options", "nosniff")
                        .body(f.getValue()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
