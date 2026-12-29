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
                        boolean shopCustomers, boolean coreDevotees, boolean lifeMembers) {
        Audience toAudience() {
            return new Audience(everyone, statuses, donors, eventNames, shopCustomers, coreDevotees, lifeMembers);
        }
    }

    /** An email to contacts (Contacts → Send email). */
    record ContentForm(@Size(max = 200) String subject, @Size(max = 10000) String message, UUID flyerId,
                       @Size(max = 60) String buttonLabel, @Size(max = 500) String buttonUrl) {
        Mailings.General toGeneral() {
            return new Mailings.General(subject, message, flyerId, buttonLabel, buttonUrl);
        }
    }

    record GeneralSendForm(@NotNull @Valid AudienceForm audience, @NotNull @Valid ContentForm content) {}

    record GeneralTestForm(@NotNull @Valid ContentForm content, @NotBlank @Email String to) {}

    record FlyerSaved(UUID id, String url) {}

    static final long MAX_FLYER_BYTES = 4L * 1024 * 1024;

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

    // ---- emails to contacts ----

    @PostMapping(path = "/api/mailings/flyers", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    FlyerSaved flyer(@org.springframework.web.bind.annotation.RequestPart("file") org.springframework.web.multipart.MultipartFile file)
            throws java.io.IOException {
        if (file.isEmpty()) throw bad("Choose a flyer image.");
        if (file.getSize() > MAX_FLYER_BYTES) throw bad("That image is too large. Please use one under 4 MB.");
        String type = file.getContentType() == null ? "" : file.getContentType().toLowerCase(java.util.Locale.ROOT);
        if (!List.of("image/jpeg", "image/png", "image/webp", "image/gif").contains(type)) {
            throw bad("Please use a JPEG, PNG, WebP or GIF image (for a PDF, save or export it as an image first).");
        }
        UUID id = mailings.saveFlyer(type, file.getBytes());
        return new FlyerSaved(id, Mailings.flyerUrl(baseUrl(), id));
    }

    @PostMapping("/api/mailings/render")
    Rendered renderGeneral(@Valid @RequestBody ContentForm f) {
        var c = mailings.renderGeneral(f.toGeneral(), baseUrl());
        return new Rendered(c.subject(), c.html());
    }

    @PostMapping("/api/mailings/test")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void testGeneral(@Valid @RequestBody GeneralTestForm f) {
        mailings.sendTestGeneral(f.content().toGeneral(), f.to().strip(), baseUrl());
    }

    @PostMapping("/api/mailings")
    @ResponseStatus(HttpStatus.CREATED)
    Mailings.MailingView sendGeneral(@Valid @RequestBody GeneralSendForm f, @AuthenticationPrincipal Jwt jwt) {
        String staff = jwt.getClaimAsString("email");
        return mailings.startGeneral(f.content().toGeneral(), f.audience().toAudience(), baseUrl(),
                staff == null ? jwt.getSubject() : staff);
    }

    @GetMapping("/api/mailings")
    List<Mailings.MailingView> generalHistory() {
        return mailings.generalHistory();
    }

    private static org.springframework.web.server.ResponseStatusException bad(String message) {
        return new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, message);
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
