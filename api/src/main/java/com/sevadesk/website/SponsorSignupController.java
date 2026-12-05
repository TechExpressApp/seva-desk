package com.sevadesk.website;

import com.sevadesk.donors.OnlineGifts;
import com.sevadesk.events.EventRegistration;
import com.sevadesk.events.EventRegistrationRepository;
import com.sevadesk.events.EventRegistrationService;
import com.sevadesk.events.EventRegistrationService.NewRegistration;
import com.sevadesk.events.EventRegistrationService.Registered;
import com.sevadesk.payments.CheckoutPaid;
import com.sevadesk.payments.GiftCheckout;
import com.sevadesk.payments.OrderCheckout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import jakarta.servlet.http.HttpServletResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Event registration with optional sponsorship, on website pages with "sponsorSignup" set (e.g. /gita-jayanti-yajna).
 * Everyone registers (name, contact details, adults and children); sponsors also choose items (e.g. Bhagavad-gita
 * chapters at $108 each) and pay by card through Stripe or by Zelle. The registration is saved first, so nobody is
 * lost if they leave the payment page; a card payment then marks it paid and is recorded as a donation.
 */
@Controller
class SponsorSignupController {

    static final List<String> FIELDS = List.of("firstName", "lastName", "email", "phone", "adults", "children",
            "participation", "payment", "zelleReference", "comments");
    static final String ATTEND = "Attend", SPONSOR = "Sponsor", CARD = "Card", ZELLE = "Zelle";

    private static final Logger log = LoggerFactory.getLogger(SponsorSignupController.class);
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9 ()\\-.]{7,40}$");

    private final SponsorSignupService signups;
    private final EventRegistrationService registrations;
    private final EventRegistrationRepository repository;
    private final OrderCheckout checkout;

    SponsorSignupController(SponsorSignupService signups, EventRegistrationService registrations,
                            EventRegistrationRepository repository, OrderCheckout checkout) {
        this.signups = signups;
        this.registrations = registrations;
        this.repository = repository;
        this.checkout = checkout;
    }

    @PostMapping("/sponsor-signup")
    String submit(@RequestParam Map<String, String> params,
                  @RequestParam(name = "chapter", required = false) List<String> chapterParams,
                  Model model, RedirectAttributes redirect, HttpServletResponse response) {
        String pageKey = clean(params.get("page"), 100);
        var page = pageKey == null ? null : site(model).pages().get(pageKey);
        if (page == null || page.sponsorSignup() == null) return notFound(response);
        var signup = page.sponsorSignup();
        if (!blank(params.get("website"))) return "redirect:/" + pageKey;   // spam trap: bots fill it in

        Map<String, String> v = new LinkedHashMap<>();
        for (String f : FIELDS) v.put(f, clean(params.get(f), f.equals("comments") ? 500 : f.equals("email") ? 254 : 100));
        List<Integer> chapters = new ArrayList<>();
        if (chapterParams != null) {
            for (String c : chapterParams) {
                try {
                    int n = Integer.parseInt(c.strip());
                    if (signup.item(n).isPresent() && !chapters.contains(n)) chapters.add(n);
                } catch (NumberFormatException ignored) {
                    // not a chapter number; ignored
                }
            }
            chapters.sort(Integer::compare);
        }
        String error = validate(v, chapters, signup);
        if (error != null) {
            model.addAttribute("page", page);
            model.addAttribute("pageKey", pageKey);
            if (page.unlisted()) WebsiteController.noIndex(model, response);
            model.addAttribute("sponsors", signups.sponsors(signup.event()));
            prepare(model, checkout.enabled(), checkout.testMode(), v, chapters, error);
            return "site/page";
        }

        var result = signups.register(signup, v, chapters);
        registrations.notifyTemple(result);                     // after the registration is saved
        var r = result.registration();
        log.info("Registration for '{}': {} ({} chapters, {})", signup.event(), v.get("participation"), chapters.size(),
                v.get("payment"));

        if (SPONSOR.equals(v.get("participation")) && CARD.equals(v.get("payment"))) {
            return payByCard(signup, pageKey, r, model);
        }
        return thanks(pageKey, r.getId(), null);
    }

    /** Thank-you page: what they registered for and, for sponsors who haven't paid yet, how to pay. */
    @GetMapping("/sponsor-signup/thanks")
    String thanks(@RequestParam(name = "page", required = false) String pageKey,
                  @RequestParam(name = "r", required = false) String id,
                  @RequestParam(required = false) String paid, @RequestParam(required = false) String cancelled,
                  @RequestParam(required = false) String error, Model model, HttpServletResponse response) {
        var page = pageKey == null ? null : site(model).pages().get(pageKey);
        if (page == null || page.sponsorSignup() == null) return notFound(response);
        var signup = page.sponsorSignup();
        var registration = find(id, signup);
        if (registration.isEmpty()) return notFound(response);
        var r = registration.get();
        var d = r.getDetails();
        WebsiteController.noIndex(model, response);

        List<SiteSettings.SponsorItem> items = new ArrayList<>();
        for (Integer n : chapters(d)) signup.item(n).ifPresent(items::add);
        boolean sponsor = SPONSOR.equals(d.get("participation"));
        boolean isPaid = "Paid".equals(d.get("paymentStatus"));
        model.addAttribute("page", page);
        model.addAttribute("pageKey", pageKey);
        model.addAttribute("signup", signup);
        model.addAttribute("reg", r);
        model.addAttribute("sponsor", sponsor);
        model.addAttribute("items", items);
        model.addAttribute("amount", d.get("amount") == null ? null : new BigDecimal(d.get("amount").toString()));
        model.addAttribute("payment", d.get("payment"));
        model.addAttribute("isPaid", isPaid);
        model.addAttribute("justPaid", paid != null && !isPaid);      // back from Stripe before its webhook arrived
        model.addAttribute("cancelled", cancelled != null);
        model.addAttribute("error", error == null || error.length() > 300 ? null : error);
        model.addAttribute("onlineEnabled", checkout.enabled());
        model.addAttribute("testMode", checkout.testMode());
        model.addAttribute("memo", r.getFirstName() + " " + r.getLastName() + " – " + signup.itemName()
                + (items.size() == 1 ? " " : "s ") + String.join(", ", items.stream().map(i -> String.valueOf(i.number())).toList()));
        return "site/sponsor-thanks";
    }

    /** "Pay by card" on the thank-you page: for someone who chose Zelle, cancelled on Stripe's page, or hit an error. */
    @PostMapping("/sponsor-signup/pay")
    String pay(@RequestParam(name = "page", required = false) String pageKey,
               @RequestParam(name = "r", required = false) String id, Model model, HttpServletResponse response) {
        var page = pageKey == null ? null : site(model).pages().get(pageKey);
        if (page == null || page.sponsorSignup() == null) return notFound(response);
        var r = find(id, page.sponsorSignup()).orElse(null);
        if (r == null) return notFound(response);
        if (!SPONSOR.equals(r.getDetails().get("participation")) || "Paid".equals(r.getDetails().get("paymentStatus"))) {
            return thanks(pageKey, r.getId(), null);
        }
        signups.choosePayment(r.getId(), CARD);
        return payByCard(page.sponsorSignup(), pageKey, r, model);
    }

    private String payByCard(SiteSettings.SponsorSignup signup, String pageKey, EventRegistration r, Model model) {
        String base = (String) model.getAttribute("baseUrl");
        String back = base + "/sponsor-signup/thanks?page=" + pageKey + "&r=" + r.getId();
        List<OrderCheckout.Line> lines = new ArrayList<>();
        for (Integer n : chapters(r.getDetails())) {
            signup.item(n).ifPresent(i -> lines.add(new OrderCheckout.Line(
                    signup.itemName() + " " + i.number() + " – " + i.name(), signup.price(), 1)));
        }
        try {
            var started = checkout.start(new OrderCheckout.Payment(SponsorSignupService.KIND, r.getId().toString(),
                    signup.event() + " – " + signup.itemName().toLowerCase(java.util.Locale.ROOT) + " sponsorship",
                    lines, BigDecimal.ZERO, null, r.getEmail(), back + "&paid", back + "&cancelled"));
            return "redirect:" + started.url();
        } catch (GiftCheckout.PaymentsUnavailable e) {
            return thanks(pageKey, r.getId(), e.getMessage());
        }
    }

    private static String thanks(String pageKey, UUID id, String error) {
        String url = "redirect:/sponsor-signup/thanks?page=" + pageKey + "&r=" + id;
        return error == null ? url : url + "&error=" + java.net.URLEncoder.encode(error, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** The registration, if the id is valid and it belongs to this page's event. */
    private Optional<EventRegistration> find(String id, SiteSettings.SponsorSignup signup) {
        UUID uuid;
        try {
            uuid = UUID.fromString(id == null ? "" : id);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        return repository.findById(uuid).filter(r -> r.getEventName().equalsIgnoreCase(signup.event())
                && r.getDetails().containsKey("participation"));
    }

    static List<Integer> chapters(Map<String, Object> details) {
        List<Integer> out = new ArrayList<>();
        if (details.get("chapters") instanceof List<?> list) {
            for (Object o : list) out.add(o instanceof Number n ? n.intValue() : Integer.parseInt(o.toString()));
        }
        return out;
    }

    /** An empty form; used by the page itself. */
    static void prepare(Model model, GiftCheckout checkout) {
        Map<String, String> v = new LinkedHashMap<>();
        for (String f : FIELDS) v.put(f, null);
        v.put("participation", ATTEND);
        v.put("adults", "1");
        prepare(model, checkout.enabled(), checkout.testMode(), v, List.of(), null);
    }

    private static void prepare(Model model, boolean onlineEnabled, boolean testMode, Map<String, String> values,
                                List<Integer> chapters, String error) {
        if (values.get("payment") == null) values.put("payment", onlineEnabled ? CARD : ZELLE);
        model.addAttribute("sv", values);
        model.addAttribute("sChapters", chapters);
        model.addAttribute("sponsorError", error);
        model.addAttribute("sponsorCardEnabled", onlineEnabled);
        model.addAttribute("testMode", testMode);
    }

    private String validate(Map<String, String> v, List<Integer> chapters, SiteSettings.SponsorSignup signup) {
        if (blank(v.get("firstName")) || blank(v.get("lastName"))) return "Please enter your first and last name.";
        if (blank(v.get("email")) || !EMAIL.matcher(v.get("email")).matches()) return "Please enter a valid email address.";
        if (blank(v.get("phone")) || !PHONE.matcher(v.get("phone")).matches())
            return "Please enter your mobile number (for example 732 555 0100).";
        Integer adults = number(v.get("adults"));
        if (adults == null || adults < 1 || adults > 50) return "Please enter the number of adults (1 to 50).";
        if (!blank(v.get("children"))) {
            Integer children = number(v.get("children"));
            if (children == null || children < 0 || children > 50) return "Please enter the number of children (0 to 50).";
        }
        String participation = v.get("participation");
        if (!ATTEND.equals(participation) && !SPONSOR.equals(participation)) return "Please choose how you'd like to participate.";
        if (SPONSOR.equals(participation)) {
            if (chapters.isEmpty()) return "Please choose at least one " + signup.itemName().toLowerCase(java.util.Locale.ROOT) + " to sponsor.";
            String payment = v.get("payment");
            if (!CARD.equals(payment) && !ZELLE.equals(payment)) return "Please choose how you'd like to pay.";
            if (CARD.equals(payment) && !checkout.enabled())
                return "Card payment isn't available right now. Please choose Zelle.";
        }
        return null;
    }

    private static Integer number(String s) {
        try {
            return s == null ? null : Integer.parseInt(s.strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String clean(String s, int max) {
        if (s == null || s.isBlank()) return null;
        String t = s.strip().replaceAll("[ \\t]+", " ");
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String notFound(HttpServletResponse response) {
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "site/not-found";
    }

    private static SiteSettings site(Model model) {
        return (SiteSettings) model.getAttribute("site");
    }
}

/** Saves sponsorship registrations and marks them paid when the card payment arrives. */
@Service
class SponsorSignupService {

    static final String KIND = "sponsorship";
    private static final Logger log = LoggerFactory.getLogger(SponsorSignupService.class);

    private final EventRegistrationService registrations;
    private final EventRegistrationRepository repository;
    private final OnlineGifts gifts;

    SponsorSignupService(EventRegistrationService registrations, EventRegistrationRepository repository,
                         OnlineGifts gifts) {
        this.registrations = registrations;
        this.repository = repository;
        this.gifts = gifts;
    }

    Registered register(SiteSettings.SponsorSignup signup, Map<String, String> v, List<Integer> chapters) {
        boolean sponsor = SponsorSignupController.SPONSOR.equals(v.get("participation"));
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("participation", v.get("participation"));
        d.put("adults", Integer.parseInt(v.get("adults")));
        d.put("children", v.get("children") == null ? 0 : Integer.parseInt(v.get("children")));
        if (sponsor) {
            d.put("chapters", chapters);
            d.put("amount", signup.price().multiply(BigDecimal.valueOf(chapters.size())).setScale(2).toPlainString());
            d.put("payment", v.get("payment"));
            d.put("paymentStatus", SponsorSignupController.CARD.equals(v.get("payment"))
                    ? "Awaiting card payment" : "Awaiting Zelle");
            if (SponsorSignupController.ZELLE.equals(v.get("payment")) && v.get("zelleReference") != null)
                d.put("zelleReference", v.get("zelleReference"));
            if (signup.fund() != null) d.put("fund", signup.fund());
        }
        if (v.get("comments") != null) d.put("comments", v.get("comments"));
        return registrations.register(new NewRegistration(signup.event(), v.get("firstName"), v.get("lastName"),
                v.get("email"), v.get("phone"), null, null, null, d));
    }

    /** One line of the public sponsor list, e.g. "Madhava Rao" – chapters [3, 7]. */
    record Sponsor(String name, List<Integer> chapters) {}

    /** Everyone who registered as a sponsor for the event, in the order they registered (paid or not). */
    @Transactional(readOnly = true)
    List<Sponsor> sponsors(String event) {
        return repository.withParticipation(event, SponsorSignupController.SPONSOR).stream()
                .map(r -> new Sponsor(r.getFirstName() + " " + r.getLastName(), SponsorSignupController.chapters(r.getDetails())))
                .filter(s -> !s.chapters().isEmpty())
                .toList();
    }

    /** They switched to card on the thank-you page. */
    @Transactional
    void choosePayment(UUID id, String payment) {
        repository.findById(id).ifPresent(r -> {
            Map<String, Object> d = new LinkedHashMap<>(r.getDetails());
            if ("Paid".equals(d.get("paymentStatus"))) return;
            d.put("payment", payment);
            d.put("paymentStatus", SponsorSignupController.CARD.equals(payment) ? "Awaiting card payment" : "Awaiting Zelle");
            r.setDetails(d);
        });
    }

    /** Stripe says the card payment went through: mark the registration paid and record the donation. */
    @EventListener
    @Transactional
    public void onPaid(CheckoutPaid paid) {
        if (!KIND.equals(paid.kind())) return;
        UUID id;
        try {
            id = UUID.fromString(paid.reference());
        } catch (IllegalArgumentException e) {
            log.warn("Stripe payment for an unknown sponsorship reference '{}'", paid.reference());
            return;
        }
        var r = repository.findById(id).orElse(null);
        if (r == null) {
            log.warn("Stripe payment for sponsorship registration {} that doesn't exist", id);
            return;
        }
        Map<String, Object> d = new LinkedHashMap<>(r.getDetails());
        if (!"Paid".equals(d.get("paymentStatus"))) {
            d.put("payment", SponsorSignupController.CARD);
            d.put("paymentStatus", "Paid");
            d.put("paidAmount", paid.amount().setScale(2).toPlainString());
            d.put("paymentReference", paid.paymentReference());
            r.setDetails(d);
            log.info("Sponsorship registration {} paid ({})", id, paid.paymentReference());
        }
        // idempotent: the payment reference is checked before recording
        String chapters = String.join(", ", SponsorSignupController.chapters(d).stream().map(String::valueOf).toList());
        gifts.record(new OnlineGifts.PaidGift(paid.paymentReference(), paid.amount(),
                d.get("fund") == null ? r.getEventName() : d.get("fund").toString(), r.getEmail(),
                r.getFirstName() + " " + r.getLastName(), r.getWhatsapp(),
                paid.paidAt() == null ? Instant.now() : paid.paidAt(),
                r.getEventName() + " · sponsored: " + chapters));
    }
}
