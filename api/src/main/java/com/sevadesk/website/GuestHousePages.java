package com.sevadesk.website;

import com.sevadesk.guesthouse.GuestHouse;
import com.sevadesk.payments.GiftCheckout;
import com.sevadesk.platform.Tenant;
import com.sevadesk.platform.TenantContext;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The public guest house pages: /guest-house lists the rooms; /guest-house/{roomId}/book shows the next three months
 * (which nights are free) and takes a request, no account needed; /guest-house/booking/{id}?key=… is the visitor's own
 * page from their email, where they pay once the temple has approved. The room's check-in instructions (which may hold
 * door codes) are never shown here: they are emailed once the stay is paid. Works without JavaScript.
 */
@Controller
class GuestHousePages {

    static final List<String> FIELDS = List.of("checkIn", "checkOut", "guests", "name", "email", "phone", "note");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US);
    private static final int MONTHS_SHOWN = 3;

    /** One day in the calendar: blank (padding), past, taken or free */
    public record Day(int day, String state, String label) {}
    public record Month(String title, List<List<Day>> weeks) {}

    private final GuestHouse guestHouse;

    GuestHousePages(GuestHouse guestHouse) {
        this.guestHouse = guestHouse;
    }

    @ModelAttribute
    void common(Model model) {
        model.addAttribute("money", new ShopController.Money(TenantContext.require().currency()));
    }

    @GetMapping("/guest-house")
    String list(Model model, HttpServletResponse response) {
        if (!enabled(model)) return notFound(response);
        model.addAttribute("rooms", guestHouse.rooms(true));
        times(model);
        return "site/guest-house";
    }

    @GetMapping("/guest-house/{roomId}/book")
    String book(@PathVariable UUID roomId, @RequestParam Map<String, String> params, Model model, HttpServletResponse response) {
        if (!enabled(model)) return notFound(response);
        Map<String, String> v = new LinkedHashMap<>();
        for (String f : FIELDS) v.put(f, clean(params.get(f)));
        return showForm(roomId, v, null, model, response);
    }

    @PostMapping("/guest-house/{roomId}/book")
    String request(@PathVariable UUID roomId, @RequestParam Map<String, String> params, Model model, HttpServletResponse response) {
        if (!enabled(model)) return notFound(response);
        Map<String, String> v = new LinkedHashMap<>();
        for (String f : FIELDS) v.put(f, clean(params.get(f)));
        if (params.get("website") != null && !params.get("website").isBlank()) {     // spam trap filled in: pretend it worked
            return "redirect:/guest-house";
        }
        try {
            var b = guestHouse.requestAsVisitor(new GuestHouse.VisitorRequest(roomId, date(v.get("checkIn")),
                    date(v.get("checkOut")), number(v.get("guests")), v.get("name"), v.get("email"), v.get("phone"),
                    v.get("note")), (String) model.getAttribute("baseUrl"));
            return "redirect:/guest-house/booking/" + b.id() + "?key=" + guestHouse.accessKey(b.id()) + "&new=1";
        } catch (IllegalArgumentException e) {
            return showForm(roomId, v, e.getMessage(), model, response);
        }
    }

    @GetMapping("/guest-house/booking/{id}")
    String booking(@PathVariable UUID id, @RequestParam(required = false) String key,
                   @RequestParam(required = false) String paid, @RequestParam(name = "new", required = false) String fresh,
                   @RequestParam(required = false) String error, Model model, HttpServletResponse response) {
        if (!enabled(model)) return notFound(response);
        try {
            var b = guestHouse.forVisitor(id, key);
            model.addAttribute("b", b);
            model.addAttribute("key", key);
            model.addAttribute("checkIn", DAY.format(b.checkIn()));
            model.addAttribute("checkOut", DAY.format(b.checkOut()));
            model.addAttribute("paid", paid != null);
            model.addAttribute("fresh", fresh != null);
            model.addAttribute("error", error == null || error.length() > 200 ? null : error);
            model.addAttribute("onlineEnabled", guestHouse.paymentsEnabled());
            times(model);
            return "site/guest-house-booking";
        } catch (IllegalArgumentException e) {
            return notFound(response);
        }
    }

    @PostMapping("/guest-house/booking/{id}/pay")
    String pay(@PathVariable UUID id, @RequestParam(required = false) String key, Model model, HttpServletResponse response) {
        if (!enabled(model)) return notFound(response);
        try {
            return "redirect:" + guestHouse.payAsVisitor(id, key, (String) model.getAttribute("baseUrl"));
        } catch (IllegalArgumentException | GiftCheckout.PaymentsUnavailable e) {
            return "redirect:/guest-house/booking/" + id + "?key=" + enc(key) + "&error=" + enc(e.getMessage());
        }
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    private String showForm(UUID roomId, Map<String, String> v, String error, Model model, HttpServletResponse response) {
        var room = guestHouse.rooms(true).stream().filter(r -> r.id().equals(roomId)).findFirst().orElse(null);
        if (room == null) return notFound(response);
        LocalDate today = LocalDate.now(TenantContext.require().zone());
        LocalDate end = YearMonth.from(today).plusMonths(MONTHS_SHOWN - 1).atEndOfMonth();
        Set<LocalDate> taken = new HashSet<>(guestHouse.availability(today, end).taken().getOrDefault(room.id(), List.of()));
        model.addAttribute("room", room);
        model.addAttribute("v", v);
        model.addAttribute("months", months(today, taken));
        model.addAttribute("today", today);
        model.addAttribute("lastDay", today.plusYears(1));
        LocalDate in = date(v.get("checkIn")), out = date(v.get("checkOut"));
        if (in != null && out != null && out.isAfter(in)) {
            long nights = ChronoUnit.DAYS.between(in, out);
            model.addAttribute("nights", nights);
            model.addAttribute("total", room.pricePerNight().multiply(java.math.BigDecimal.valueOf(nights)));
        }
        model.addAttribute("error", error);
        times(model);
        if (error != null) response.setStatus(HttpStatus.UNPROCESSABLE_ENTITY.value());
        return "site/guest-house-book";
    }

    /** This month and the next two, Monday first; each night marked free, taken or past. */
    static List<Month> months(LocalDate today, Set<LocalDate> taken) {
        var title = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US);
        var label = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US);
        List<Month> months = new ArrayList<>();
        YearMonth ym = YearMonth.from(today);
        for (int m = 0; m < MONTHS_SHOWN; m++, ym = ym.plusMonths(1)) {
            List<List<Day>> weeks = new ArrayList<>();
            List<Day> week = new ArrayList<>();
            int pad = ym.atDay(1).getDayOfWeek().getValue() - DayOfWeek.MONDAY.getValue();
            for (int i = 0; i < pad; i++) week.add(new Day(0, "blank", ""));
            for (int d = 1; d <= ym.lengthOfMonth(); d++) {
                LocalDate date = ym.atDay(d);
                String state = date.isBefore(today) ? "past" : taken.contains(date) ? "taken" : "free";
                String text = label.format(date) + (state.equals("taken") ? ": booked" : state.equals("free") ? ": free" : "");
                week.add(new Day(d, state, text));
                if (week.size() == 7) {
                    weeks.add(week);
                    week = new ArrayList<>();
                }
            }
            if (!week.isEmpty()) {
                while (week.size() < 7) week.add(new Day(0, "blank", ""));
                weeks.add(week);
            }
            months.add(new Month(title.format(ym), weeks));
        }
        return months;
    }

    private void times(Model model) {
        var s = guestHouse.settings();
        model.addAttribute("checkInTime", TIME.format(s.checkInTime()));
        model.addAttribute("checkOutTime", TIME.format(s.checkOutTime()));
    }

    private static boolean enabled(Model model) {
        var temple = (Tenant) model.getAttribute("temple");
        return temple != null && (temple.getEnabledModules() == null || temple.getEnabledModules().contains("guesthouse"));
    }

    private static String notFound(HttpServletResponse response) {
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "site/not-found";
    }

    private static String clean(String s) {
        if (s == null) return null;
        String v = s.strip();
        return v.isEmpty() ? null : v.length() > 1000 ? v.substring(0, 1000) : v;
    }

    private static LocalDate date(String s) {
        try {
            return s == null ? null : LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static int number(String s) {
        try {
            return s == null ? 1 : Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String enc(String s) {
        return s == null ? "" : URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
