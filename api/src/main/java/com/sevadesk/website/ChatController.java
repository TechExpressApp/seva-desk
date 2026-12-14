package com.sevadesk.website;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sevadesk.events.EventService;
import com.sevadesk.platform.Tenant;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The website's "Ask Prabhuji" box. A visitor first gives their name and an email or WhatsApp number
 * (/chat/visitor); each question is then sent to /chat with the conversation so far (kept in the browser).
 * Each person may ask a limited number of questions a day, and the temple's daily spend on answers is capped.
 */
@RestController
@RequestMapping("/api/public")
class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    static final int MAX_QUESTION = 500;
    static final int MAX_TURNS = 12;
    static final int MAX_HISTORY_CHARS = 12_000;

    /** updates: ticked "Keep me updated about temple events" (email and WhatsApp consent on the contact). */
    record Visitor(String fullName, String email, String whatsapp, Boolean updates, String website) {}

    record Welcome(UUID visitor, String fullName, int questionsLeft, String message) {}

    record Message(String role, String text) {}

    record Question(UUID visitor, List<Message> messages) {}

    /** signIn: the visitor must give their details (again) before asking. */
    record Answer(String answer, List<AskPrabhuji.Source> sources, Integer questionsLeft, boolean signIn) {}

    private final AskPrabhuji prabhuji;
    private final ChatVisitors visitors;
    private final ChatLimits limits;
    private final TenantRepository tenants;
    private final EventService events;
    private final ObjectMapper json;
    private final int perVisitorPerDay;
    private final long budgetMicros;
    private final long reserveMicros;

    ChatController(AskPrabhuji prabhuji, ChatVisitors visitors, ChatLimits limits, TenantRepository tenants,
                   EventService events, ObjectMapper json,
                   @Value("${sevadesk.chat.per-visitor-per-day:25}") int perVisitorPerDay,
                   @Value("${sevadesk.chat.daily-budget-usd:1.00}") BigDecimal dailyBudget,
                   @Value("${sevadesk.chat.budget-reserve-usd:0.10}") BigDecimal reserve) {
        this.prabhuji = prabhuji;
        this.visitors = visitors;
        this.limits = limits;
        this.tenants = tenants;
        this.events = events;
        this.json = json;
        this.perVisitorPerDay = perVisitorPerDay;
        this.budgetMicros = dailyBudget.movePointRight(6).longValue();
        this.reserveMicros = reserve.movePointRight(6).longValue();
    }

    /**
     * "Before we begin": name and an email or WhatsApp number. The same email or number is the same person, and the
     * same contact in SevaDesk.
     */
    @PostMapping("/chat/visitor")
    ResponseEntity<Welcome> visitor(@RequestBody(required = false) Visitor v, HttpServletRequest request) {
        if (chatSettings() == null) {
            return welcome(HttpStatus.SERVICE_UNAVAILABLE, "Ask Prabhuji isn't available on this website.");
        }
        if (!sameSite(request)) return welcome(HttpStatus.FORBIDDEN, "Please use the temple's website.");
        if (v == null) return welcome(HttpStatus.BAD_REQUEST, "Please enter your full name, and your email or WhatsApp number.");
        var details = ChatVisitors.check(v.fullName(), v.email(), v.whatsapp());
        if (details.isEmpty()) {
            return welcome(HttpStatus.BAD_REQUEST, "Please enter your full name, and a valid email or WhatsApp number.");
        }
        if (v.website() != null && !v.website().isBlank()) {           // a bot filled in the hidden field
            return welcome(HttpStatus.BAD_REQUEST, "Please enter your full name, and your email or WhatsApp number.");
        }
        UUID id = visitors.register(details.get(), Boolean.TRUE.equals(v.updates()));
        int left = Math.max(0, perVisitorPerDay - visitors.questions(id, today()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Welcome(id, details.get().fullName(), left, null));
    }

    @PostMapping("/chat")
    ResponseEntity<Answer> ask(@RequestBody(required = false) Question question, HttpServletRequest request) {
        var temple = tenants.findById(TenantContext.require().id()).orElseThrow();
        var site = site(temple);
        if (!prabhuji.enabled() || site.chat() == null) {
            return reply(HttpStatus.SERVICE_UNAVAILABLE, "Ask Prabhuji isn't available on this website.", null);
        }
        if (!sameSite(request)) return reply(HttpStatus.FORBIDDEN, "Please ask from the temple's website.", null);
        if (question == null || question.visitor() == null || !visitors.exists(question.visitor())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore())
                    .body(new Answer("Please tell us your name, and your email or WhatsApp number, before asking.",
                            List.of(), null, true));
        }
        List<AskPrabhuji.Turn> turns = conversation(question);
        if (turns == null) {
            return reply(HttpStatus.BAD_REQUEST, "Please type a question of up to " + MAX_QUESTION + " characters.", null);
        }

        UUID visitor = question.visitor();
        LocalDate day = today();
        int asked = visitors.questions(visitor, day);
        if (asked >= perVisitorPerDay) {
            return reply(HttpStatus.TOO_MANY_REQUESTS, "Thank you for all your questions today! You can ask up to "
                    + perVisitorPerDay + " questions a day. Please come back tomorrow, or contact the temple directly.", 0);
        }
        if (visitors.spentMicros(day) + reserveMicros > budgetMicros) {
            log.info("Ask Prabhuji: daily budget reached for {}", TenantContext.require().slug());
            return reply(HttpStatus.TOO_MANY_REQUESTS, "Prabhuji has answered many questions today and is resting now. "
                    + "Please come back tomorrow, or contact the temple directly.", perVisitorPerDay - asked);
        }
        if (!limits.take(request.getRemoteAddr())) {
            return reply(HttpStatus.TOO_MANY_REQUESTS, "So many questions from this connection! Please rest a little "
                    + "and ask again in an hour.", perVisitorPerDay - asked);
        }

        try {
            var r = prabhuji.ask(temple.getName(), SiteKnowledge.website(temple, site),
                    SiteKnowledge.today(events.upcomingPublished(25), TenantContext.require().zone()), turns);
            visitors.record(visitor, day, r.costMicros());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(new Answer(r.text(), r.sources(), perVisitorPerDay - asked - 1, false));
        } catch (AskPrabhuji.Unavailable e) {
            log.warn("Ask Prabhuji could not answer: {}", e.getMessage());
            if (e.costMicros() > 0) visitors.record(visitor, day, e.costMicros());
            return reply(HttpStatus.SERVICE_UNAVAILABLE, "Forgive me, I can't answer right now. Please try again in "
                    + "a few minutes.", null);
        }
    }

    /**
     * The conversation, oldest first, ending with the visitor's new question; null if it is missing or too long.
     * Older turns are dropped to keep requests small; the first turn sent is always the visitor's.
     */
    static List<AskPrabhuji.Turn> conversation(Question q) {
        if (q == null || q.messages() == null || q.messages().isEmpty()) return null;
        var all = q.messages();
        var last = all.get(all.size() - 1);
        if (last == null || !"user".equals(last.role()) || last.text() == null
                || last.text().isBlank() || last.text().length() > MAX_QUESTION) return null;

        List<AskPrabhuji.Turn> kept = new ArrayList<>();
        int chars = 0;
        boolean expectVisitor = true;           // walking backwards: visitor, Prabhuji, visitor, ...
        for (int i = all.size() - 1; i >= 0 && kept.size() < MAX_TURNS; i--) {
            var m = all.get(i);
            if (m == null || m.text() == null || m.text().isBlank()) break;
            boolean visitor = "user".equals(m.role());
            if (visitor != expectVisitor || (!visitor && !"assistant".equals(m.role()))) break;
            chars += m.text().length();
            if (chars > MAX_HISTORY_CHARS) break;
            kept.add(0, new AskPrabhuji.Turn(visitor, m.text().strip()));
            expectVisitor = !expectVisitor;
        }
        if (!kept.get(0).fromVisitor()) kept.remove(0);
        return kept;
    }

    private SiteSettings.Chat chatSettings() {
        if (!prabhuji.enabled()) return null;
        return site(tenants.findById(TenantContext.require().id()).orElseThrow()).chat();
    }

    private SiteSettings site(Tenant temple) {
        return json.convertValue(temple.getSite() == null ? Map.of() : temple.getSite(), SiteSettings.class);
    }

    private static LocalDate today() {
        return LocalDate.now(TenantContext.require().zone());
    }

    /** The Android and iOS apps (Capacitor), as allowed for the API in SecurityConfig. */
    private static final java.util.Set<String> APP_ORIGINS = java.util.Set.of("capacitor://localhost", "https://localhost", "http://localhost");

    /** Browsers send Origin with a POST: refuse requests posted from other websites (the temple's apps are fine). */
    private static boolean sameSite(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null) return true;
        if (APP_ORIGINS.contains(origin)) return true;          // the temple's Android / iOS app
        try {
            String host = URI.create(origin).getHost();
            return host != null && host.equalsIgnoreCase(request.getServerName());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static ResponseEntity<Answer> reply(HttpStatus status, String message, Integer questionsLeft) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(new Answer(message, List.of(), questionsLeft, false));
    }

    private static ResponseEntity<Welcome> welcome(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(new Welcome(null, null, 0, message));
    }
}
