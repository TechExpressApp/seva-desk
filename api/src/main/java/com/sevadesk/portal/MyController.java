package com.sevadesk.portal;

import com.sevadesk.shop.PrasadPickup;
import com.sevadesk.shop.Shop;
import com.sevadesk.shop.ShopOrder;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sevadesk.contacts.Contact;
import com.sevadesk.contacts.ContactRepository;
import com.sevadesk.contacts.Family;
import com.sevadesk.events.Event;
import com.sevadesk.events.EventRegistrationRepository;
import com.sevadesk.events.EventRegistrationService;
import com.sevadesk.events.EventService;
import com.sevadesk.payments.GiftCheckout;
import com.sevadesk.platform.Tenant;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import com.sevadesk.website.SiteSettings;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The app's own pages for every signed-in person, devotee or staff: their profile, giving history, event registrations,
 * upcoming events, donating, and the temple's songs. "Your" records are the contacts with your sign-in email, which
 * was confirmed before you could sign in, so nobody can see another person's history. Nothing here takes the id of a
 * contact, donation or registration, so it can't be pointed at someone else's.
 */
@RestController
@RequestMapping("/api/me")
class MyController {

    // ---- what the app shows ---------------------------------------------------------------------------------------

    /** Your details as the temple has them (from your contact record, if there is one yet). */
    record Profile(String email, String firstName, String lastName, String phone, String addressLine1,
                   String addressLine2, String city, String state, String zip, String country, LocalDate birthDate,
                   String initiatedName, Family family, boolean okToEmail, boolean okToWhatsapp) {}

    record ProfileUpdate(@Size(min = 1, max = 100) String firstName, @Size(max = 100) String lastName,
                         @Size(max = 30) @Pattern(regexp = "^$|^\\+?[0-9 ()\\-.]{7,30}$", message = "must be a phone number") String phone,
                         @Size(max = 200) String addressLine1, @Size(max = 200) String addressLine2,
                         @Size(max = 100) String city, @Size(max = 100) String state, @Size(max = 20) String zip,
                         @Size(max = 100) String country, LocalDate birthDate, @Size(max = 100) String initiatedName, @Valid Family family,
                         boolean okToEmail, boolean okToWhatsapp) {}

    record MyRegistration(String eventName, UUID eventId, Instant registeredAt, Instant eventStartsAt) {}

    record UpcomingEvent(UUID id, String slug, String title, String summary, String description, Instant startsAt,
                         Instant endsAt, String location, String pictureUrl, boolean registered) {}

    record EventSignUp(@Size(max = 30) @Pattern(regexp = "^\\+?[0-9 ()\\-.]{7,30}$", message = "must be a phone number") String phone,
                       @Size(min = 1, max = 100) String city, @Size(min = 1, max = 100) String state,
                       @NotNull @Min(0) @Max(120) Integer age) {}

    record DonateOptions(List<Option> options, boolean allowOther, List<String> frequencies, boolean coverFees,
                         boolean cardEnabled, boolean testMode, List<OtherWay> otherWays, String currency) {
        record Option(int index, String label, BigDecimal amount) {}
        record OtherWay(String label, String detail) {}
    }

    /** option: an index into the options, or null for "other" with amount. */
    record DonateRequest(Integer option, BigDecimal amount, @NotNull String frequency, boolean coverFees,
                         @Size(max = 100) String occasion) {}

    record CheckoutUrl(String url) {}

    record Song(String key, String title, String body) {}

    /** One of your paid gift shop orders (orders still waiting for payment are not shown). */
    record MyOrder(String orderNumber, Instant placedAt, String status, String statusLabel, String delivery,
                   String pickup, String shippingAddress, String trackingNumber, List<MyOrderItem> items,
                   BigDecimal subtotal, BigDecimal discount, String couponCode, BigDecimal shipping, BigDecimal total,
                   String currency) {}

    record MyOrderItem(String name, int quantity, BigDecimal unitPrice, BigDecimal lineTotal) {}

    // ---------------------------------------------------------------------------------------------------------------

    private final ContactRepository contacts;
    private final EventRegistrationRepository registrations;
    private final EventRegistrationService registrationService;
    private final EventService events;
    private final GiftCheckout checkout;
    private final TenantRepository tenants;
    private final ObjectMapper json;
    private final Shop shop;

    MyController(ContactRepository contacts, EventRegistrationRepository registrations,
                 EventRegistrationService registrationService,
                 EventService events, GiftCheckout checkout, TenantRepository tenants, ObjectMapper json, Shop shop) {
        this.shop = shop;
        this.contacts = contacts;
        this.registrations = registrations;
        this.registrationService = registrationService;
        this.events = events;
        this.checkout = checkout;
        this.tenants = tenants;
        this.json = json;
    }

    // ---- profile --------------------------------------------------------------------------------------------------

    @GetMapping("/profile")
    @Transactional(readOnly = true)
    Profile profile(@AuthenticationPrincipal Jwt jwt) {
        String email = email(jwt);
        var c = primary(email);
        if (c == null) {
            String[] name = nameFrom(jwt);
            return new Profile(email, name[0], name[1], null, null, null, null, null, null, null, null, null,
                    new Family(null, List.of()), true, true);
        }
        Map<String, Object> f = c.getCustomFields() == null ? Map.of() : c.getCustomFields();
        return new Profile(email, c.getFirstName(), c.getLastName(), c.getPhone(), str(f.get("addressLine1")),
                str(f.get("addressLine2")), c.getCity(), str(f.get("state")), str(f.get("zip")), str(f.get("country")), c.getBirthDate(),
                c.getInitiatedName(), c.getFamily(), c.isConsentEmail(), c.isConsentWhatsapp());
    }

    /** Saves your details on your contact record, creating one if the temple doesn't have you yet. */
    @PutMapping("/profile")
    @Transactional
    Profile updateProfile(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ProfileUpdate u) {
        String email = email(jwt);
        if (u.firstName() == null || u.firstName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Please enter your first name.");
        }
        if (u.birthDate() != null && (u.birthDate().isAfter(LocalDate.now()) || u.birthDate().getYear() < 1900)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Please check your birth date.");
        }
        var c = primary(email);
        if (c == null) {
            c = new Contact(u.firstName().strip(), blank(u.lastName()));
            c.setEmail(email);
            Map<String, Object> f = new HashMap<>();
            f.put("source", "app");
            c.setCustomFields(f);
        }
        c.setFirstName(u.firstName().strip());
        c.setLastName(blank(u.lastName()));
        c.setPhone(blank(u.phone()));
        c.setCity(blank(u.city()));
        c.setBirthDate(u.birthDate());
        c.setInitiatedName(u.initiatedName());
        if (u.family() != null) c.setFamily(u.family());
        c.setConsentEmail(u.okToEmail());
        c.setConsentWhatsapp(u.okToWhatsapp());
        Map<String, Object> f = new HashMap<>(c.getCustomFields() == null ? Map.of() : c.getCustomFields());
        put(f, "addressLine1", u.addressLine1());
        put(f, "addressLine2", u.addressLine2());
        put(f, "state", u.state());
        put(f, "zip", u.zip());
        put(f, "country", u.country());
        c.setCustomFields(f);
        contacts.save(c);
        return profile(jwt);
    }

    // ---- giving ---------------------------------------------------------------------------------------------------

    /** Your gift shop orders, newest first: those placed with your sign-in email and paid. */
    @GetMapping("/orders")
    List<MyOrder> orders(@AuthenticationPrincipal Jwt jwt) {
        String currency = TenantContext.require().currency();
        return shop.ordersFor(email(jwt)).stream().map(o -> new MyOrder(
                o.getOrderNumber(), o.getPaidAt() != null ? o.getPaidAt() : o.getCreatedAt(), o.getStatus().name(),
                o.getStatus().label(), o.getDelivery().name(),
                o.getPickupDate() == null ? null : PrasadPickup.describe(o.getPickupDate()),
                o.getDelivery() == ShopOrder.Delivery.SHIP ? o.shippingAddress() : null, o.getTrackingNumber(),
                o.getItems().stream().map(i -> new MyOrderItem(i.getProductName(), i.getQuantity(), i.getUnitPrice(),
                        i.getLineTotal())).toList(),
                o.getSubtotal(), o.getDiscount(), o.getCouponCode(), o.getShipping(), o.getTotal(), currency)).toList();
    }

    // ---- events ---------------------------------------------------------------------------------------------------

    @GetMapping("/registrations")
    @Transactional(readOnly = true)
    List<MyRegistration> registrations(@AuthenticationPrincipal Jwt jwt) {
        List<UUID> mine = contactIds(email(jwt));
        if (mine.isEmpty()) return List.of();
        return registrations.findByContactIdInOrderByCreatedAtDesc(mine).stream()
                .map(r -> new MyRegistration(r.getEventName(), r.getEventId(), r.getCreatedAt(),
                        r.getEventId() == null ? null : events.find(r.getEventId()).map(Event::getStartsAt).orElse(null)))
                .toList();
    }

    /** Upcoming published events, marked when you're already registered. */
    @GetMapping("/events")
    @Transactional(readOnly = true)
    List<UpcomingEvent> upcoming(@AuthenticationPrincipal Jwt jwt) {
        var mine = registeredEventNames(email(jwt));
        return events.upcomingPublished(50).stream()
                .map(e -> new UpcomingEvent(e.getId(), e.getSlug(), e.getTitle(), e.getSummary(), e.getDescription(),
                        e.getStartsAt(), e.getEndsAt(), e.getLocation(), e.getPictureUrl(),
                        mine.contains(e.getTitle().toLowerCase(Locale.ROOT))))
                .toList();
    }

    /** Registers you (and records your details on your contact, as the website's form does). */
    @PostMapping("/events/{id}/register")
    @ResponseStatus(HttpStatus.CREATED)
    MyRegistration register(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @Valid @RequestBody EventSignUp s) {
        String email = email(jwt);
        var event = events.upcomingPublished(200).stream().filter(e -> e.getId().equals(id)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "This event is not open for registration."));
        if (registeredEventNames(email).contains(event.getTitle().toLowerCase(Locale.ROOT))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You're already registered for this event.");
        }
        if (s.phone() == null || s.city() == null || s.city().isBlank() || s.state() == null || s.state().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Please enter your phone number, city and state.");
        }
        var c = primary(email);
        if (c == null) {
            // Their confirmed email is who they are: make sure a contact with it exists, so the registration is filed
            // under them and never under someone else who happens to share their name.
            String[] name = nameFrom(jwt);
            c = new Contact(name[0].isBlank() ? email : name[0], name[1].isBlank() ? null : name[1]);
            c.setEmail(email);
            c.setPhone(s.phone().strip());
            c.setCity(s.city().strip());
            Map<String, Object> f = new HashMap<>();
            f.put("source", "app");
            c.setCustomFields(f);
            c = contacts.saveAndFlush(c);
        }
        String[] name = {c.getFirstName(), c.getLastName()};
        var result = registrationService.register(new EventRegistrationService.NewRegistration(event.getTitle(),
                name[0], name[1] == null || name[1].isBlank() ? "-" : name[1], email, s.phone().strip(),
                s.city().strip(), s.state().strip(), s.age()));
        registrationService.notifyTemple(result);
        var r = result.registration();
        return new MyRegistration(r.getEventName(), r.getEventId(), r.getCreatedAt(), event.getStartsAt());
    }

    // ---- donate ---------------------------------------------------------------------------------------------------

    @GetMapping("/donate")
    DonateOptions donateOptions() {
        var donate = site().donate();
        var tenant = TenantContext.require();
        if (donate == null) {
            return new DonateOptions(List.of(), false, List.of("ONE_TIME"), false, false, false, List.of(), tenant.currency());
        }
        List<DonateOptions.Option> options = new ArrayList<>();
        for (int i = 0; i < donate.options().size(); i++) {
            var o = donate.options().get(i);
            options.add(new DonateOptions.Option(i, o.label(), o.amount()));
        }
        return new DonateOptions(options, donate.allowOther(), donate.frequencies(), donate.coverFees(),
                checkout.enabled(), checkout.testMode(),
                donate.offline().stream().map(w -> new DonateOptions.OtherWay(w.label(), w.detail())).toList(),
                tenant.currency());
    }

    /** Starts a card payment on Stripe's page (the app opens the returned address in the browser). */
    @PostMapping("/donate")
    CheckoutUrl donate(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody DonateRequest r) {
        var donate = site().donate();
        if (donate == null || !checkout.enabled()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Card giving isn't available yet. Please use one of the other ways to give.");
        }
        GiftCheckout.Frequency f;
        try {
            f = GiftCheckout.Frequency.valueOf(r.frequency().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            f = null;
        }
        if (f == null || !donate.frequencies().contains(f.name())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Please choose how often to give.");
        }
        BigDecimal amount;
        String label;
        String fund = donate.defaultFund();
        if (r.option() != null) {
            if (r.option() < 0 || r.option() >= donate.options().size()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Please choose a donation option.");
            }
            var o = donate.options().get(r.option());
            amount = o.amount();
            label = o.label();
            if (o.fund() != null) fund = o.fund();
        } else {
            if (!donate.allowOther() || r.amount() == null || r.amount().scale() > 2
                    || r.amount().compareTo(new BigDecimal("5")) < 0 || r.amount().compareTo(new BigDecimal("50000")) > 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Please enter an amount between $5 and $50,000.");
            }
            amount = r.amount().setScale(2);
            label = "Donation";
        }
        String occasion = r.occasion() == null || r.occasion().isBlank() ? null : r.occasion().strip();
        var gift = new GiftCheckout.Gift(amount, r.coverFees() && donate.coverFees(), f, fund, label, occasion,
                email(jwt), null, null);
        try {
            return new CheckoutUrl(checkout.start(gift, templeName(), baseUrl()));
        } catch (GiftCheckout.PaymentsUnavailable e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        }
    }

    // ---- songs ----------------------------------------------------------------------------------------------------

    /** The temple's song pages (the website menu's "Vaishnava Songs"), with their words. */
    @GetMapping("/songs")
    List<Song> songs() {
        var site = site();
        List<Song> out = new ArrayList<>();
        for (var item : site.menu()) {
            if (!item.hasChildren() || !item.label().toLowerCase(Locale.ROOT).contains("song")) continue;
            for (var child : item.children()) {
                String key = child.href() == null ? "" : child.href().replaceFirst("^/", "");
                var page = site.pages().get(key);
                if (page != null) out.add(new Song(key, child.label(), page.body()));
            }
        }
        return out;
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    /** The sign-in email. It was confirmed before the person could sign in (staff are invited by email). */
    private static String email(Jwt jwt) {
        String email = jwt.getClaimAsString("email");
        if (email == null || email.isBlank()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please sign in again.");
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private List<UUID> contactIds(String email) {
        return contacts.findAllByEmailIgnoreCase(email).stream().map(Contact::getId).toList();
    }

    /** The oldest contact with this email: the one the app shows and edits. */
    private Contact primary(String email) {
        return contacts.findFirstByEmailIgnoreCaseOrderByCreatedAtAsc(email).orElse(null);
    }

    private java.util.Set<String> registeredEventNames(String email) {
        List<UUID> mine = contactIds(email);
        if (mine.isEmpty()) return java.util.Set.of();
        return registrations.findByContactIdInOrderByCreatedAtDesc(mine).stream()
                .map(r -> r.getEventName().toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
    }

    private static String[] nameFrom(Jwt jwt) {
        String n = jwt.getClaimAsString("name");
        if (n == null || n.isBlank()) return new String[]{"", ""};
        int sp = n.strip().lastIndexOf(' ');
        return sp < 0 ? new String[]{n.strip(), ""} : new String[]{n.substring(0, sp).strip(), n.substring(sp + 1).strip()};
    }

    private SiteSettings site() {
        Tenant t = tenants.findById(TenantContext.require().id()).orElseThrow();
        return json.convertValue(t.getSite() == null ? Map.of() : t.getSite(), SiteSettings.class);
    }

    private String templeName() {
        return tenants.findById(TenantContext.require().id()).map(Tenant::getName).orElse("the temple");
    }

    private static String baseUrl() {
        return ServletUriComponentsBuilder.fromCurrentContextPath().toUriString();
    }

    private static String str(Object o) {
        return o == null || o.toString().isBlank() ? null : o.toString();
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static void put(Map<String, Object> map, String key, String value) {
        if (value == null || value.isBlank()) map.remove(key);
        else map.put(key, value.strip());
    }
}
