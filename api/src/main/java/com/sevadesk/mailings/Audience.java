package com.sevadesk.mailings;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Who an announcement goes to. Only contacts who agreed to receive email ("OK to email") and have an email address
 * are ever included. The chosen groups are combined: a contact in any of them receives the email, once.
 *
 * @param everyone     all contacts who agreed to email (the other choices are then not needed)
 * @param statuses     devotee statuses, e.g. PRACTICING
 * @param donors       contacts with at least one (not voided) donation
 * @param eventNames   people who registered for any of these events or courses
 * @param shopCustomers people with a paid gift shop order
 * @param coreDevotees contacts marked as core devotees
 * @param lifeMembers  ISKCON life members
 */
record Audience(boolean everyone, List<String> statuses, boolean donors, List<String> eventNames, boolean shopCustomers,
                boolean coreDevotees, boolean lifeMembers) {

    Audience(boolean everyone, List<String> statuses, boolean donors, List<String> eventNames, boolean shopCustomers) {
        this(everyone, statuses, donors, eventNames, shopCustomers, false, false);
    }

    static final String CORE = "c.core_devotee";
    static final String LIFE = "exists (select 1 from life_member m where m.contact_id = c.id and m.status = 'ACTIVE')";

    static final List<String> STATUSES = List.of("VISITOR", "PRACTICING", "SHELTER", "FIRST_INITIATED", "SECOND_INITIATED");

    Audience {
        statuses = statuses == null ? List.of() : statuses.stream().filter(STATUSES::contains).distinct().toList();
        eventNames = eventNames == null ? List.of()
                : eventNames.stream().filter(n -> n != null && !n.isBlank()).map(String::strip).distinct().limit(50).toList();
    }

    boolean isEmpty() {
        return !everyone && statuses.isEmpty() && !donors && eventNames.isEmpty() && !shopCustomers && !coreDevotees && !lifeMembers;
    }

    /** In words, for the mailing history, e.g. "Donors, Practicing devotees, Registered for: Gita course". */
    String describe() {
        if (everyone) return "All contacts who agreed to email";
        List<String> parts = new ArrayList<>();
        if (coreDevotees) parts.add("Core devotees");
        if (lifeMembers) parts.add("Life members");
        for (String s : statuses) parts.add(label(s));
        if (donors) parts.add("Donors");
        if (shopCustomers) parts.add("Gift shop customers");
        if (!eventNames.isEmpty()) parts.add("Registered for: " + String.join(", ", eventNames));
        String text = String.join("; ", parts);
        return text.length() > 1000 ? text.substring(0, 997) + "…" : text;
    }

    static String label(String status) {
        return switch (status) {
            case "VISITOR" -> "Visitors";
            case "PRACTICING" -> "Practicing devotees";
            case "SHELTER" -> "Devotees with shelter";
            case "FIRST_INITIATED" -> "First initiated devotees";
            case "SECOND_INITIATED" -> "Second initiated devotees";
            default -> status;
        };
    }

    record Person(UUID contactId, String email, String firstName) {}

    /** Reads contacts across modules with plain SQL; row-level security keeps it to the current temple. */
    @Component
    static class Query {

        private final NamedParameterJdbcTemplate jdbc;

        Query(NamedParameterJdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        List<Person> people(Audience a) {
            if (a.isEmpty()) return List.of();
            var p = new MapSqlParameterSource();
            List<String> any = new ArrayList<>();
            if (a.everyone()) any.add("true");
            if (!a.statuses().isEmpty()) {
                any.add("c.devotee_status in (:statuses)");
                p.addValue("statuses", a.statuses());
            }
            if (a.coreDevotees()) any.add(CORE);
            if (a.lifeMembers()) any.add(LIFE);
            if (a.donors()) {
                any.add("exists (select 1 from donation d where d.contact_id = c.id and d.status = 'RECORDED')");
            }
            if (!a.eventNames().isEmpty()) {
                any.add("exists (select 1 from event_registration r where r.contact_id = c.id and lower(r.event_name) in (:events))");
                p.addValue("events", a.eventNames().stream().map(n -> n.toLowerCase(Locale.ROOT)).toList());
            }
            if (a.shopCustomers()) {
                any.add("exists (select 1 from shop_order o where o.paid_at is not null and "
                        + "(o.contact_id = c.id or lower(o.customer_email) = lower(c.email)))");
            }
            String sql = """
                    select distinct on (lower(c.email)) c.id, lower(trim(c.email)) as email, c.first_name
                      from contact c
                     where c.consent_email and c.email is not null and c.email like '%@%'
                       and (""" + String.join(" or ", any) + ") order by lower(c.email), c.created_at";
            return jdbc.query(sql, p, (rs, i) -> new Person(rs.getObject("id", UUID.class), rs.getString("email"),
                    rs.getString("first_name")));
        }

        /** Choices for the admin screen, with how many people (who agreed to email) each one reaches. */
        Options options() {
            var none = new MapSqlParameterSource();
            int everyone = count("true", none);
            List<Option> statuses = new ArrayList<>();
            for (String s : STATUSES) {
                statuses.add(new Option(s, label(s), count("c.devotee_status = :s", new MapSqlParameterSource("s", s))));
            }
            int donors = count("exists (select 1 from donation d where d.contact_id = c.id and d.status = 'RECORDED')", none);
            int shop = count("exists (select 1 from shop_order o where o.paid_at is not null and "
                    + "(o.contact_id = c.id or lower(o.customer_email) = lower(c.email)))", none);
            List<Option> events = jdbc.query("""
                    select r.event_name, count(distinct lower(c.email)) as people, max(r.created_at) as latest
                      from event_registration r join contact c on c.id = r.contact_id
                     where c.consent_email and c.email like '%@%'
                     group by r.event_name order by latest desc limit 100""", none,
                    (rs, i) -> new Option(rs.getString("event_name"), rs.getString("event_name"), rs.getInt("people")));
            return new Options(everyone, statuses, donors, events, shop, count(CORE, none), count(LIFE, none));
        }

        private int count(String condition, MapSqlParameterSource p) {
            Integer n = jdbc.queryForObject("select count(distinct lower(c.email)) from contact c "
                    + "where c.consent_email and c.email like '%@%' and (" + condition + ")", p, Integer.class);
            return n == null ? 0 : n;
        }
    }

    record Option(String value, String label, int people) {}

    record Options(int everyone, List<Option> statuses, int donors, List<Option> events, int shopCustomers,
                   int coreDevotees, int lifeMembers) {}
}
