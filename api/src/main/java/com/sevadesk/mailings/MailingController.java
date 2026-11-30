package com.sevadesk.mailings;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.util.List;
import java.util.UUID;

/** Admin API for event announcement emails (Events → Email). */
@RestController
@PreAuthorize("hasAnyRole('ADMIN','EVENT_COORDINATOR')")
class MailingController {

    record AudienceForm(boolean everyone, List<String> statuses, boolean donors, List<String> eventNames,
                        boolean shopCustomers) {
        Audience toAudience() {
            return new Audience(everyone, statuses, donors, eventNames, shopCustomers);
        }
    }

    record SendForm(@NotNull @Valid AudienceForm audience, @Size(max = 3000) String message) {}

    record TestForm(@Size(max = 3000) String message, @NotBlank @Email String to) {}

    record PreviewForm(@Size(max = 3000) String message) {}

    record Rendered(String subject, String html) {}

    private final Mailings mailings;

    MailingController(Mailings mailings) {
        this.mailings = mailings;
    }

    @GetMapping("/api/mailings/audience-options")
    Audience.Options options() {
        return mailings.options();
    }

    @PostMapping("/api/mailings/audience-count")
    Mailings.Preview count(@RequestBody AudienceForm audience) {
        return mailings.preview(audience.toAudience());
    }

    @PostMapping("/api/events/{eventId}/mailings/render")
    Rendered render(@PathVariable UUID eventId, @Valid @RequestBody PreviewForm f) {
        var c = mailings.render(eventId, f.message(), baseUrl());
        return new Rendered(c.subject(), c.html());
    }

    @PostMapping("/api/events/{eventId}/mailings/test")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void test(@PathVariable UUID eventId, @Valid @RequestBody TestForm f) {
        mailings.sendTest(eventId, f.message(), f.to().strip(), baseUrl());
    }

    @PostMapping("/api/events/{eventId}/mailings")
    @ResponseStatus(HttpStatus.CREATED)
    Mailings.MailingView send(@PathVariable UUID eventId, @Valid @RequestBody SendForm f, @AuthenticationPrincipal Jwt jwt) {
        String staff = jwt.getClaimAsString("email");
        return mailings.start(eventId, f.audience().toAudience(), f.message(), baseUrl(), staff == null ? jwt.getSubject() : staff);
    }

    @GetMapping("/api/events/{eventId}/mailings")
    List<Mailings.MailingView> history(@PathVariable UUID eventId) {
        return mailings.history(eventId);
    }

    @PostMapping("/api/mailings/{mailingId}/cancel")
    Mailings.MailingView cancel(@PathVariable UUID mailingId) {
        return mailings.cancel(mailingId);
    }

    /** The address staff are using (e.g. https://test.iskconsomerset.org), for links and the flyer in the email. */
    private static String baseUrl() {
        return ServletUriComponentsBuilder.fromCurrentContextPath().toUriString();
    }
}
