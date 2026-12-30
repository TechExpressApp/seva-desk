package com.sevadesk.website;

import com.sevadesk.platform.Tenant;
import com.sevadesk.volunteers.VolunteerServices;
import com.sevadesk.volunteers.VolunteerServices.OpenService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * The public /volunteer page: upcoming services that anyone can do (qualification Anyone) with places left, in the
 * next 60 days. Join opens the SevaDesk app on that service; visitors sign in or create an account there first.
 * Who has signed up is never shown here.
 */
@Controller
class VolunteerPages {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d", Locale.US);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMM", Locale.US);
    private static final DateTimeFormatter WEEKDAY = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US);

    /** One service as the page shows it. */
    public record Slot(UUID id, String name, String day, String month, String when, String notes, int placesLeft) {
        public String placesText() { return placesLeft + (placesLeft == 1 ? " place left" : " places left"); }
    }

    private final VolunteerServices volunteers;

    VolunteerPages(VolunteerServices volunteers) {
        this.volunteers = volunteers;
    }

    @GetMapping("/volunteer")
    String list(Model model, HttpServletResponse response) {
        var temple = (Tenant) model.getAttribute("temple");
        if (temple == null || (temple.getEnabledModules() != null && !temple.getEnabledModules().contains("volunteers"))) {
            response.setStatus(HttpStatus.NOT_FOUND.value());
            return "site/not-found";
        }
        model.addAttribute("slots", slots(volunteers.openToAnyone()));
        return "site/volunteer";
    }

    static List<Slot> slots(List<OpenService> open) {
        return open.stream().map(s -> new Slot(s.id(), s.name(), DAY.format(s.date()), MONTH.format(s.date()),
                WEEKDAY.format(s.date()) + ", " + time(s.startTime()) + " – " + time(s.endTime()), s.notes(),
                Math.max(0, s.needed() - s.taken()))).toList();
    }

    private static String time(LocalTime t) {
        return TIME.format(t);
    }
}
