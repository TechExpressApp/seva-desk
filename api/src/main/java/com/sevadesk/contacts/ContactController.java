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
                       DevoteeStatus devoteeStatus, Boolean coreDevotee,
                       Map<String, Object> customFields, boolean consentEmail, boolean consentWhatsapp,
                       @Valid Address address) {}

    /** The postal address (kept in the contact's custom fields, as the app profile and the import keep it). */
    record Address(@Size(max = 200) String addressLine1, @Size(max = 200) String addressLine2,
                   @Size(max = 100) String state, @Size(max = 20) String zip, @Size(max = 100) String country) {}

    record ContactView(UUID id, String firstName, String lastName, String fullName, String email, String phone,
                       String city, String gotra, String nakshatra, LocalDate birthDate, Family family,
                       String initiatedName, String spiritualMaster, DevoteeStatus devoteeStatus, boolean coreDevotee,
                       Map<String, Object> customFields, boolean consentEmail, boolean consentWhatsapp) {
        static ContactView of(Contact c) {
            return new ContactView(c.getId(), c.getFirstName(), c.getLastName(), c.getFullName(), c.getEmail(),
                    c.getPhone(), c.getCity(), c.getGotra(), c.getNakshatra(), c.getBirthDate(), c.getFamily(),
                    c.getInitiatedName(), c.getSpiritualMaster(), c.getDevoteeStatus(), c.isCoreDevotee(),
                    c.getCustomFields(), c.isConsentEmail(), c.isConsentWhatsapp());
        }
    }

    /**
     * What a contact is linked to. A contact can be deleted (e.g. a duplicate) only when all are zero: donations
     * (voided ones too, as receipts stay on record), expenses, gift shop orders and event registrations.
     */
    record ContactLinks(long donations, long expenses, long orders, long registrations, boolean canDelete, String reason) {}

    /** otherId: the duplicate that is folded into the contact in the path, then deleted. */
    record MergeRequest(@jakarta.validation.constraints.NotNull UUID otherId) {}

    /** The contact that was kept, and how many records moved to it from the duplicate. */
    record MergeResult(ContactView contact, long donations, long expenses, long orders, long registrations) {}

    /** Every table that links to a contact. Fixed names only (never user input). */
    private static final List<String> LINKED_TABLES = List.of("donation", "expense", "shop_order", "event_registration",
            "event_mailing_recipient", "chat_visitor", "tax_letter_email",
            "volunteer_assignment", "birthday_greeting", "guest_booking", "donor_year_total", "life_member", "sadhana_report");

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
        // "Ramesh  Samarasam" finds "Ramesh Samarasam": the full name is searched too, with spaces tidied
        var result = q.isBlank() ? contacts.findAll(pageable) : contacts.search(q.strip().replaceAll("\\s+", " "), pageable);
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

    /**
     * Merges a duplicate into this contact: its donations, expenses, gift shop orders, event registrations, mailings
     * and chats move here; details this contact is missing (email, phone, city, address, family, ...) are taken from
     * the duplicate; then the duplicate is deleted. If either record opted out of email or WhatsApp, the merged one
     * stays opted out. Administrators only.
     */
    @PostMapping("/{id}/merge")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    MergeResult merge(@PathVariable UUID id, @Valid @RequestBody MergeRequest req) {
        if (id.equals(req.otherId())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose two different contacts.");
        var keep = find(id);
        var other = find(req.otherId());
        var moved = linksOf(other);
        // both on the same volunteer service: keep one assignment (a devotee is on a service once)
        jdbc.update("""
                delete from volunteer_assignment a where a.contact_id = ?
                   and exists (select 1 from volunteer_assignment b where b.service_id = a.service_id and b.contact_id = ?)""",
                other.getId(), keep.getId());
        // both life members: keep the kept contact's membership
        jdbc.update("""
                delete from life_member o where o.contact_id = ?
                   and exists (select 1 from life_member k where k.contact_id = ?)""", other.getId(), keep.getId());
        // both have a total for the same earlier year: add them up on the kept contact
        jdbc.update("""
                update donor_year_total k set amount = k.amount + o.amount,
                       gifts = case when k.gifts is null or o.gifts is null then null else k.gifts + o.gifts end
                from donor_year_total o
                where k.contact_id = ? and o.contact_id = ? and o.year = k.year and o.source = k.source""",
                keep.getId(), other.getId());
        jdbc.update("""
                delete from donor_year_total o where o.contact_id = ?
                   and exists (select 1 from donor_year_total k where k.contact_id = ? and k.year = o.year and k.source = o.source)""",
                other.getId(), keep.getId());
        // both have a sadhana report for the same month under the same name: keep the kept contact's
        jdbc.update("""
                delete from sadhana_report o where o.contact_id = ?
                   and exists (select 1 from sadhana_report k where k.contact_id = ? and k.report_month = o.report_month
                                  and k.person_key = o.person_key)""", other.getId(), keep.getId());
        for (String table : LINKED_TABLES) {
            jdbc.update("update " + table + " set contact_id = ? where contact_id = ?", keep.getId(), other.getId());
        }
        if (blank(keep.getLastName())) keep.setLastName(other.getLastName());
        if (blank(keep.getEmail())) keep.setEmail(other.getEmail());
        if (blank(keep.getPhone())) keep.setPhone(other.getPhone());
        if (blank(keep.getCity())) keep.setCity(other.getCity());
        if (blank(keep.getGotra())) keep.setGotra(other.getGotra());
        if (blank(keep.getNakshatra())) keep.setNakshatra(other.getNakshatra());
        if (keep.getBirthDate() == null) keep.setBirthDate(other.getBirthDate());
        if (keep.getInitiatedName() == null) keep.setInitiatedName(other.getInitiatedName());
        if (keep.getSpiritualMaster() == null) keep.setSpiritualMaster(other.getSpiritualMaster());
        if (keep.getDevoteeStatus() == null) keep.setDevoteeStatus(other.getDevoteeStatus());
        if (other.isCoreDevotee()) keep.setCoreDevotee(true);
        // address, family and other details kept in custom fields: add the ones this contact doesn't have
        var fields = new java.util.HashMap<>(keep.getCustomFields());
        other.getCustomFields().forEach((k, v) -> {
            if (v != null && (fields.get(k) == null || "".equals(fields.get(k)))) fields.put(k, v);
        });
        keep.setCustomFields(fields);
        keep.setConsentEmail(keep.isConsentEmail() && other.isConsentEmail());
        keep.setConsentWhatsapp(keep.isConsentWhatsapp() && other.isConsentWhatsapp());
        contacts.delete(other);
        contacts.flush();
        return new MergeResult(ContactView.of(keep), moved.donations(), moved.expenses(), moved.orders(),
                moved.registrations());
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private ContactLinks linksOf(Contact c) {
        long donations = count("donation", c.getId());
        long expenses = count("expense", c.getId());
        long orders = count("shop_order", c.getId());
        long registrations = count("event_registration", c.getId());
        long bookings = count("guest_booking", c.getId());
        long earlier = count("donor_year_total", c.getId());
        long member = count("life_member", c.getId());
        List<String> parts = new ArrayList<>();
        if (donations > 0) parts.add(plural(donations, "donation"));
        if (expenses > 0) parts.add(plural(expenses, "expense"));
        if (orders > 0) parts.add(plural(orders, "gift shop order"));
        if (registrations > 0) parts.add(plural(registrations, "event registration"));
        if (bookings > 0) parts.add(plural(bookings, "guest house booking"));
        if (member > 0) parts.add("a life membership");
        if (earlier > 0) parts.add(earlier == 1 ? "a giving total from an earlier year" : "giving totals from " + earlier + " earlier years");
        String reason = parts.isEmpty() ? null : c.getFullName() + " can't be deleted: they have "
                + String.join(", ", parts) + ". Only contacts with no donations, expenses, orders or event "
                + "registrations, guest house bookings or earlier giving can be deleted.";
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

    private static void setOrRemove(Map<String, Object> fields, String key, String value) {
        if (value == null || value.isBlank()) fields.remove(key);
        else fields.put(key, value.strip());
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
        if (f.address() != null) {
            Map<String, Object> fields = new java.util.HashMap<>(c.getCustomFields() == null ? Map.of() : c.getCustomFields());
            setOrRemove(fields, "addressLine1", f.address().addressLine1());
            setOrRemove(fields, "addressLine2", f.address().addressLine2());
            setOrRemove(fields, "state", f.address().state());
            setOrRemove(fields, "zip", f.address().zip());
            setOrRemove(fields, "country", f.address().country());
            c.setCustomFields(fields);
        }
        if (f.family() != null) c.setFamily(f.family());
        c.setConsentEmail(f.consentEmail());
        c.setConsentWhatsapp(f.consentWhatsapp());
        c.setInitiatedName(f.initiatedName());
        c.setSpiritualMaster(f.spiritualMaster());
        c.setDevoteeStatus(f.devoteeStatus());
        if (f.coreDevotee() != null) c.setCoreDevotee(f.coreDevotee());
    }
}
