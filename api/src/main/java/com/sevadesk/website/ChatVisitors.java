package com.sevadesk.website;

import com.sevadesk.platform.TenantContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * People who use "Ask Prabhuji" (name and an email or WhatsApp number), and how many questions each has asked and
 * what the answers cost, per day. Days are the temple's own calendar days.
 */
@Component
class ChatVisitors {

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    /** What a visitor typed, checked and tidied: email in lower case, WhatsApp as + and digits. */
    record Details(String fullName, String email, String whatsapp) {}

    private final JdbcTemplate jdbc;

    ChatVisitors(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The details, or empty when the name is missing or neither a valid email nor a valid WhatsApp number is given. */
    static Optional<Details> check(String fullName, String email, String whatsapp) {
        String name = fullName == null ? "" : fullName.strip().replaceAll("\\s+", " ");
        if (name.length() < 2 || name.length() > 100) return Optional.empty();
        String mail = email == null || email.isBlank() ? null : email.strip().toLowerCase(Locale.ROOT);
        if (mail != null && (mail.length() > 200 || !EMAIL.matcher(mail).matches())) return Optional.empty();
        String phone = null;
        if (whatsapp != null && !whatsapp.isBlank()) {
            String digits = whatsapp.replaceAll("[^0-9]", "");
            if (digits.length() < 7 || digits.length() > 15) return Optional.empty();
            phone = (whatsapp.strip().startsWith("+") ? "+" : "") + digits;
        }
        if (mail == null && phone == null) return Optional.empty();
        return Optional.of(new Details(name, mail, phone));
    }

    /** The visitor with this email or WhatsApp number (so the daily limit follows the person), or a new one. */
    UUID register(Details d) {
        for (int attempt = 0; ; attempt++) {
            List<UUID> found = jdbc.queryForList("""
                    select id from chat_visitor where email = ? or whatsapp = ?
                    order by created_at limit 1""", UUID.class, d.email(), d.whatsapp());   // "= null" never matches
            if (!found.isEmpty()) {
                UUID id = found.get(0);
                jdbc.update("update chat_visitor set full_name = ?, last_seen_at = now() where id = ?", d.fullName(), id);
                return id;
            }
            try {
                return jdbc.queryForObject("""
                        insert into chat_visitor (tenant_id, full_name, email, whatsapp) values (?, ?, ?, ?) returning id""",
                        UUID.class, TenantContext.require().id(), d.fullName(), d.email(), d.whatsapp());
            } catch (DuplicateKeyException e) {
                if (attempt > 0) throw e;                    // registered at the same moment: use that row
            }
        }
    }

    boolean exists(UUID visitor) {
        return jdbc.update("update chat_visitor set last_seen_at = now() where id = ?", visitor) == 1;
    }

    int questions(UUID visitor, LocalDate day) {
        List<Integer> n = jdbc.queryForList("select questions from chat_usage where visitor_id = ? and day = ?",
                Integer.class, visitor, day);
        return n.isEmpty() ? 0 : n.get(0);
    }

    /** What the temple's answers have cost so far on this day, in millionths of a US dollar. */
    long spentMicros(LocalDate day) {
        Long sum = jdbc.queryForObject("select coalesce(sum(cost_micros), 0) from chat_usage where tenant_id = ? and day = ?",
                Long.class, TenantContext.require().id(), day);
        return sum == null ? 0 : sum;
    }

    void record(UUID visitor, LocalDate day, long costMicros) {
        jdbc.update("""
                insert into chat_usage (tenant_id, visitor_id, day, questions, cost_micros) values (?, ?, ?, 1, ?)
                on conflict (visitor_id, day) do update
                set questions = chat_usage.questions + 1, cost_micros = chat_usage.cost_micros + excluded.cost_micros""",
                TenantContext.require().id(), visitor, day, costMicros);
    }
}
