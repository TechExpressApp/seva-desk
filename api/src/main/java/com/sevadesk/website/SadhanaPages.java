package com.sevadesk.website;

import com.sevadesk.contacts.DevoteeStatus;
import com.sevadesk.sadhana.SadhanaReports;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.Month;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The monthly sadhana form at /sadhana. No account needed. The thank-you page never says whether the person was
 * already in the temple's contacts.
 */
@Controller
class SadhanaPages {

    static final List<String> FIELDS = List.of("month", "year", "firstName", "lastName", "status", "initiatedName",
            "email", "phone", "rounds", "makesUpRounds", "followsPrinciples", "principlesDifficulty", "offersBhoga",
            "bhogaDifficulty", "readsDaily", "readingDifficulty", "feelsBliss", "assistance");

    private static final Map<String, String> STATUS_LABELS = new LinkedHashMap<>();
    static {
        STATUS_LABELS.put(DevoteeStatus.FIRST_INITIATED.name(), "First Initiation");
        STATUS_LABELS.put(DevoteeStatus.SECOND_INITIATED.name(), "Second Initiation");
        STATUS_LABELS.put(DevoteeStatus.SHELTER.name(), "Shelter");
        STATUS_LABELS.put(DevoteeStatus.PRACTICING.name(), "Practicing devotee");
    }

    private final SadhanaReports reports;

    SadhanaPages(SadhanaReports reports) {
        this.reports = reports;
    }

    @GetMapping("/sadhana")
    String form(@RequestParam(required = false) String sent, Model model) {
        Map<String, String> v = new LinkedHashMap<>();
        for (String f : FIELDS) v.put(f, null);
        var now = reports.currentMonth();
        v.put("month", String.valueOf(now.getMonthValue()));
        v.put("year", String.valueOf(now.getYear()));
        model.addAttribute("sent", sent != null);
        return show(v, null, model);
    }

    @PostMapping("/sadhana")
    String send(@RequestParam Map<String, String> params, Model model, HttpServletResponse response) {
        String trap = params.get("website");
        if (trap != null && !trap.isBlank()) return "redirect:/sadhana?sent";          // bots
        Map<String, String> v = new LinkedHashMap<>();
        for (String f : FIELDS) v.put(f, clean(params.get(f)));
        try {
            reports.submit(new SadhanaReports.Submission(month(v), v.get("firstName"), v.get("lastName"),
                    status(v.get("status")), v.get("initiatedName"), v.get("email"), v.get("phone"),
                    number(v.get("rounds")), yesNo(v.get("makesUpRounds")), yesNo(v.get("followsPrinciples")),
                    v.get("principlesDifficulty"), yesNo(v.get("offersBhoga")), v.get("bhogaDifficulty"),
                    yesNo(v.get("readsDaily")), v.get("readingDifficulty"), yesNo(v.get("feelsBliss")),
                    v.get("assistance")));
            return "redirect:/sadhana?sent";
        } catch (IllegalArgumentException e) {
            response.setStatus(HttpStatus.UNPROCESSABLE_ENTITY.value());
            model.addAttribute("sent", false);
            return show(v, e.getMessage(), model);
        }
    }

    private String show(Map<String, String> v, String error, Model model) {
        Map<String, String> months = new LinkedHashMap<>();
        for (Month m : Month.values()) months.put(String.valueOf(m.getValue()), m.getDisplayName(TextStyle.FULL, Locale.US));
        int year = reports.currentMonth().getYear();
        model.addAttribute("months", months);
        model.addAttribute("years", List.of(String.valueOf(year), String.valueOf(year - 1)));
        model.addAttribute("statuses", STATUS_LABELS);
        model.addAttribute("roundChoices", SadhanaReports.ROUNDS.stream().map(String::valueOf).toList());
        model.addAttribute("v", v);
        model.addAttribute("error", error);
        return "site/sadhana";
    }

    private static YearMonth month(Map<String, String> v) {
        Integer m = number(v.get("month")), y = number(v.get("year"));
        return m == null || y == null || m < 1 || m > 12 || y < 2000 || y > 2100 ? null : YearMonth.of(y, m);
    }

    private static DevoteeStatus status(String s) {
        return s != null && STATUS_LABELS.containsKey(s) ? DevoteeStatus.valueOf(s) : null;
    }

    private static Integer number(String s) {
        return s != null && s.matches("[0-9]{1,4}") ? Integer.valueOf(s) : null;
    }

    private static Boolean yesNo(String s) {
        return "yes".equals(s) ? Boolean.TRUE : "no".equals(s) ? Boolean.FALSE : null;
    }

    private static String clean(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
