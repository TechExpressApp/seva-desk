package com.sevadesk.website;

import com.sevadesk.payments.GiftCheckout;
import com.sevadesk.platform.Tenant;
import com.sevadesk.seva.PriestServices;
import com.sevadesk.seva.PriestServices.Place;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The public Priest / Pujari service pages: /priest-services lists the services and the priests with their weekly
 * hours; /priest-services/{id}/book shows the free times on a chosen day and takes the request (no account needed);
 * /priest-services/booking/{id}?key=… is the visitor's own page from their email, where they pay once the temple
 * has confirmed. Works without JavaScript: choosing a day reloads the page with that day's times.
 */
@Controller
class PriestServicePages {

    static final List<String> FIELDS = List.of("priestId", "starts", "place", "address", "name", "email", "phone",
            "gotra", "nakshatra", "note");

    private final PriestServices seva;

    PriestServicePages(PriestServices seva) {
        this.seva = seva;
    }

    @ModelAttribute
    void common(Model model) {
        model.addAttribute("money", new ShopController.Money(com.sevadesk.platform.TenantContext.require().currency()));
    }

    @GetMapping("/priest-services")
    String list(Model model, HttpServletResponse response) {
        if (!enabled(model)) return notFound(response);
        var services = seva.services(true);
        var priests = seva.priests(true);
        model.addAttribute("services", services);
        model.addAttribute("priests", priests);
        Map<UUID, List<String>> hours = new LinkedHashMap<>();
        for (var p : priests) hours.put(p.id(), PriestServices.hoursText(p));
        model.addAttribute("hours", hours);
        Map<UUID, String> serviceNames = new LinkedHashMap<>();
        for (var s : services) serviceNames.put(s.id(), s.name());
        model.addAttribute("serviceNames", serviceNames);
        return "site/priest-services";
    }

    @GetMapping("/priest-services/{id}/book")
    String book(@PathVariable UUID id, @RequestParam(required = false) String date,
                @RequestParam Map<String, String> params, Model model, HttpServletResponse response) {
        if (!enabled(model)) return notFound(response);
        Map<String, String> v = new LinkedHashMap<>();
        for (String f : FIELDS) v.put(f, clean(params.get(f)));
        return showForm(id, parse(date), v, null, model, response);
    }

    @PostMapping("/priest-services/{id}/book")
    String request(@PathVariable UUID id, @RequestParam Map<String, String> params, Model model, HttpServletResponse response) {
        if (!enabled(model)) return notFound(response);
        Map<String, String> v = new LinkedHashMap<>();
        for (String f : FIELDS) v.put(f, clean(params.get(f)));
        LocalDate date = parse(params.get("date"));
        if (params.get("website") != null && !params.get("website").isBlank()) {     // spam trap filled in: pretend it worked
            return "redirect:/priest-services";
        }
        try {
            var b = seva.request(new PriestServices.Request(id, uuid(v.get("priestId")), date, time(v.get("starts")),
                    place(v.get("place")), v.get("address"), v.get("name"), v.get("email"), v.get("phone"),
                    v.get("gotra"), v.get("nakshatra"), v.get("note")));
            return "redirect:/priest-services/booking/" + b.id() + "?key=" + keyOf(b) + "&new=1";
        } catch (IllegalArgumentException e) {
            return showForm(id, date, v, e.getMessage(), model, response);
        }
    }

    @GetMapping("/priest-services/booking/{id}")
    String booking(@PathVariable UUID id, @RequestParam(required = false) String key,
                   @RequestParam(required = false) String paid, @RequestParam(name = "new", required = false) String fresh,
                   @RequestParam(required = false) String error, Model model, HttpServletResponse response) {
        if (!enabled(model)) return notFound(response);
        try {
            var b = seva.forVisitor(id, key);
            model.addAttribute("b", b);
            model.addAttribute("key", key);
            model.addAttribute("when", PriestServices.when(b));
            model.addAttribute("paid", paid != null);
            model.addAttribute("fresh", fresh != null);
            model.addAttribute("error", error == null || error.length() > 200 ? null : error);
            model.addAttribute("onlineEnabled", seva.paymentsEnabled());
            return "site/priest-booking";
        } catch (IllegalArgumentException e) {
            return notFound(response);
        }
    }

    @PostMapping("/priest-services/booking/{id}/pay")
    String pay(@PathVariable UUID id, @RequestParam(required = false) String key, Model model, HttpServletResponse response) {
        if (!enabled(model)) return notFound(response);
        try {
            return "redirect:" + seva.pay(id, key, (String) model.getAttribute("baseUrl"));
        } catch (IllegalArgumentException | GiftCheckout.PaymentsUnavailable e) {
            return "redirect:/priest-services/booking/" + id + "?key=" + enc(key) + "&error=" + enc(e.getMessage());
        }
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    private String showForm(UUID id, LocalDate date, Map<String, String> v, String error, Model model, HttpServletResponse response) {
        PriestServices.PriestService s;
        try {
            s = seva.service(id);
        } catch (IllegalArgumentException e) {
            return notFound(response);
        }
        if (!s.active()) return notFound(response);
        var priests = seva.priests(true).stream()
                .filter(p -> p.serviceIds().isEmpty() || p.serviceIds().contains(s.id())).toList();
        UUID priestId = uuid(v.get("priestId"));
        model.addAttribute("s", s);
        model.addAttribute("priests", priests);
        model.addAttribute("v", v);
        model.addAttribute("date", date);
        model.addAttribute("first", seva.firstBookableDay());
        model.addAttribute("last", seva.lastBookableDay());
        model.addAttribute("slots", date == null ? List.of() : seva.slots(s.id(), date, priestId));
        model.addAttribute("dayText", date == null ? null : date.format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.US)));
        model.addAttribute("timeFormat", DateTimeFormatter.ofPattern("h:mm a", Locale.US));
        model.addAttribute("error", error);
        if (error != null) response.setStatus(HttpStatus.UNPROCESSABLE_ENTITY.value());
        return "site/priest-book";
    }

    private String keyOf(PriestServices.Booking b) {
        // the key is not part of Booking (it is never sent to staff screens); read it for the redirect
        return seva.accessKey(b.id());
    }

    private static boolean enabled(Model model) {
        var temple = (Tenant) model.getAttribute("temple");
        return temple != null && (temple.getEnabledModules() == null || temple.getEnabledModules().contains("seva"));
    }

    private static String notFound(HttpServletResponse response) {
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "site/not-found";
    }

    private static String clean(String s) {
        if (s == null) return null;
        String v = s.strip();
        if (v.isEmpty()) return null;
        return v.length() > 1000 ? v.substring(0, 1000) : v;
    }

    private static LocalDate parse(String s) {
        try {
            return s == null || s.isBlank() ? null : LocalDate.parse(s.strip());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static LocalTime time(String s) {
        try {
            return s == null ? null : LocalTime.parse(s);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static UUID uuid(String s) {
        try {
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Place place(String s) {
        try {
            return s == null ? null : Place.valueOf(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String enc(String s) {
        return java.net.URLEncoder.encode(s == null ? "" : s, java.nio.charset.StandardCharsets.UTF_8);
    }
}
