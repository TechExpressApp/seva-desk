package com.sevadesk.contacts;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/contacts")
@PreAuthorize("hasAnyRole('ADMIN','TREASURER','FRONT_DESK','EVENT_COORDINATOR','VOLUNTEER_COORDINATOR')")
class ContactController {

    record ContactForm(@NotBlank @Size(max = 100) String firstName, @Size(max = 100) String lastName,
                       @Email String email, @Size(max = 30) String phone, String city,
                       String gotra, String nakshatra, LocalDate birthDate, @Valid Family family,
                       @Size(max = 100) String initiatedName, @Size(max = 100) String spiritualMaster,
                       DevoteeStatus devoteeStatus,
                       Map<String, Object> customFields, boolean consentEmail, boolean consentWhatsapp) {}

    record ContactView(UUID id, String firstName, String lastName, String fullName, String email, String phone,
                       String city, String gotra, String nakshatra, LocalDate birthDate, Family family,
                       String initiatedName, String spiritualMaster, DevoteeStatus devoteeStatus,
                       Map<String, Object> customFields, boolean consentEmail, boolean consentWhatsapp) {
        static ContactView of(Contact c) {
            return new ContactView(c.getId(), c.getFirstName(), c.getLastName(), c.getFullName(), c.getEmail(),
                    c.getPhone(), c.getCity(), c.getGotra(), c.getNakshatra(), c.getBirthDate(), c.getFamily(),
                    c.getInitiatedName(), c.getSpiritualMaster(), c.getDevoteeStatus(),
                    c.getCustomFields(), c.isConsentEmail(), c.isConsentWhatsapp());
        }
    }

    /**
     * What a contact is linked to. A contact can be deleted (e.g. a duplicate) only when all are zero: donations
     * (voided ones too, as receipts stay on record), expenses, gift shop orders and event registrations.
     */
    record ContactLinks(long donations, long expenses, long orders, long registrations, boolean canDelete, String reason) {}

    private final ContactRepository contacts;
    private final JdbcTemplate jdbc;

    ContactController(ContactRepository contacts, JdbcTemplate jdbc) {
        this.contacts = contacts;
        this.jdbc = jdbc;
    }

    @GetMapping
    Page<ContactView> list(@RequestParam(defaultValue = "") String q,
                           @RequestParam(defaultValue = "0") int page,
                           @RequestParam(defaultValue = "25") int size) {
        var pageable = PageRequest.of(page, Math.min(size, 100), Sort.by("firstName", "lastName"));
        var result = q.isBlank() ? contacts.findAll(pageable) : contacts.search(q.trim(), pageable);
        return result.map(ContactView::of);
    }

    @GetMapping("/{id}")
    ContactView get(@PathVariable UUID id) {
        return ContactView.of(find(id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    ContactView create(@Valid @RequestBody ContactForm form) {
        var c = new Contact(form.firstName(), form.lastName());
        apply(c, form);
        return ContactView.of(contacts.save(c));
    }

    @PutMapping("/{id}")
    @Transactional
    ContactView update(@PathVariable UUID id, @Valid @RequestBody ContactForm form) {
        var c = find(id);
        apply(c, form);
        return ContactView.of(c);
    }

    @GetMapping("/{id}/links")
    @Transactional(readOnly = true)
    ContactLinks links(@PathVariable UUID id) {
        return linksOf(find(id));
    }

    /** Deletes a contact with no donations, expenses, orders or registrations. Administrators only. */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void delete(@PathVariable UUID id) {
        var c = find(id);
        var links = linksOf(c);
        if (!links.canDelete()) throw new ResponseStatusException(HttpStatus.CONFLICT, links.reason());
        // mailing recipients and website chat visitors keep their history: their link is cleared (on delete set null)
        contacts.delete(c);
        contacts.flush();
    }

    private ContactLinks linksOf(Contact c) {
        long donations = count("donation", c.getId());
        long expenses = count("expense", c.getId());
        long orders = count("shop_order", c.getId());
        long registrations = count("event_registration", c.getId());
        List<String> parts = new ArrayList<>();
        if (donations > 0) parts.add(plural(donations, "donation"));
        if (expenses > 0) parts.add(plural(expenses, "expense"));
        if (orders > 0) parts.add(plural(orders, "gift shop order"));
        if (registrations > 0) parts.add(plural(registrations, "event registration"));
        String reason = parts.isEmpty() ? null : c.getFullName() + " can't be deleted: they have "
                + String.join(", ", parts) + ". Only contacts with no donations, expenses, orders or event "
                + "registrations can be deleted.";
        return new ContactLinks(donations, expenses, orders, registrations, parts.isEmpty(), reason);
    }

    /** Fixed table names only (never user input). Row-level security keeps it to this temple. */
    private long count(String table, UUID contactId) {
        Long n = jdbc.queryForObject("select count(*) from " + table + " where contact_id = ?", Long.class, contactId);
        return n == null ? 0 : n;
    }

    private static String plural(long n, String noun) {
        return n + " " + noun + (n == 1 ? "" : "s");
    }

    private Contact find(UUID id) {
        return contacts.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Contact not found"));
    }

    private static void apply(Contact c, ContactForm f) {
        c.setFirstName(f.firstName());
        c.setLastName(f.lastName());
        c.setEmail(f.email());
        c.setPhone(f.phone());
        c.setCity(f.city());
        c.setGotra(f.gotra());
        c.setNakshatra(f.nakshatra());
        c.setBirthDate(f.birthDate());
        // Only replace custom fields when the caller sends them, so the admin form (which doesn't)
        // never wipes details captured elsewhere, such as an initiated name from the website.
        if (f.customFields() != null) c.setCustomFields(f.customFields());
        if (f.family() != null) c.setFamily(f.family());
        c.setConsentEmail(f.consentEmail());
        c.setConsentWhatsapp(f.consentWhatsapp());
        c.setInitiatedName(f.initiatedName());
        c.setSpiritualMaster(f.spiritualMaster());
        c.setDevoteeStatus(f.devoteeStatus());
    }
}
