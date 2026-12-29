package com.sevadesk.members;

import com.sevadesk.platform.Mailer;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * ISKCON life members. A donor becomes one the day their total giving (recorded donations plus earlier-year totals,
 * as "Total given" on the Donors page) reaches the limit, $3,333 by default, and stays one: a later void doesn't take
 * it away. Staff can also add a member by hand. Membership is for life: members can't be removed. Each member gets
 * an ID such as IS/2026/1000 (prefix / year they became a member / running number from 1000), and one welcome email
 * if they have an email address and agreed to emails.
 */
@Service
public class LifeMembers {

    private static final Logger log = LoggerFactory.getLogger(LifeMembers.class);

    /** IS/2026/1022: letters, the year, the number */
    static final java.util.regex.Pattern MEMBER_ID = java.util.regex.Pattern.compile("[A-Z]{1,6}/\\d{4}/\\d{1,6}");

    public record Member(UUID contactId, String memberId, String name, String email, String phone, LocalDate memberSince, String source,
                         String status, String welcome, Instant welcomedAt, BigDecimal totalGiven, String note,
                         String addedBy) {}

    private final JdbcTemplate jdbc;
    private final Mailer mailer;
    private final TenantRepository tenants;
    private final BigDecimal limit;
    private final String idPrefix;

    LifeMembers(JdbcTemplate jdbc, Mailer mailer, TenantRepository tenants,
                @Value("${sevadesk.members.life-member-total:3333}") BigDecimal limit,
                @Value("${sevadesk.members.id-prefix:IS}") String idPrefix) {
        this.idPrefix = idPrefix;
        this.jdbc = jdbc;
        this.mailer = mailer;
        this.tenants = tenants;
        this.limit = limit;
    }

    public BigDecimal limit() {
        return limit;
    }

    /**
     * Adds every donor whose total has reached the limit and isn't a member yet (or removed), with the date the
     * total got there, then sends any welcome emails still due. @return how many members were added
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int refresh() {
        var tenant = TenantContext.require();
        String zone = tenant.zone().getId();
        List<UUID> added = jdbc.queryForList("""
                with gifts as (
                  select contact_id, donated_at as at, amount from donation where status = 'RECORDED' and contact_id is not null
                  union all
                  select contact_id, make_timestamptz(year, 12, 31, 12, 0, 0, ?), amount from donor_year_total
                ), running as (
                  select contact_id, at, sum(amount) over (partition by contact_id order by at rows unbounded preceding) as total
                  from gifts
                ), reached as (
                  select contact_id, min(at) as at from running where total >= ? group by contact_id
                )
                insert into life_member (tenant_id, contact_id, member_since, source)
                select ?, r.contact_id, (r.at at time zone ?)::date, 'AUTO'
                from reached r
                where not exists (select 1 from life_member m where m.contact_id = r.contact_id)
                returning contact_id""", UUID.class, zone, limit, tenant.id(), zone);
        if (!added.isEmpty()) log.info("{} new life members for {}", added.size(), tenant.slug());
        assignIds();
        sendWelcomes();
        return added.size();
    }

    /**
     * Gives an ID to every active member who has none (not to anyone taken off the list), in the order they became members: prefix / year / the next number
     * after the highest one in use (1000 for the first).
     */
    void assignIds() {
        List<Map<String, Object>> waiting = jdbc.queryForList("""
                select id, extract(year from member_since)::int as year from life_member
                where member_id is null and status = 'ACTIVE' order by member_since, created_at""");
        for (var w : waiting) {
            Integer highest = jdbc.queryForObject("""
                    select max(substring(member_id from '/([0-9]+)$')::int) from life_member where member_id is not null""",
                    Integer.class);
            int next = Math.max(highest == null ? 999 : highest, 999) + 1;
            jdbc.update("update life_member set member_id = ? where id = ? and member_id is null",
                    idPrefix + "/" + w.get("year") + "/" + next, w.get("id"));
        }
    }

    /** Corrects a member's ID, e.g. to match a card they already have. */
    @Transactional
    public void setMemberId(UUID contactId, String memberId) {
        String id = memberId == null ? "" : memberId.strip().toUpperCase(Locale.ROOT);
        if (!MEMBER_ID.matcher(id).matches()) throw new IllegalArgumentException("Write the ID like " + idPrefix + "/2026/1000.");
        Integer taken = jdbc.queryForObject("select count(*) from life_member where member_id = ? and contact_id <> ?",
                Integer.class, id, contactId);
        if (taken != null && taken > 0) throw new IllegalArgumentException(id + " is already another member's ID.");
        if (jdbc.update("update life_member set member_id = ? where contact_id = ?", id, contactId) == 0) {
            throw new IllegalArgumentException("This contact isn't a life member.");
        }
    }

    /** Welcome emails for members who haven't had one (only when email is set up; failed sends are tried again). */
    void sendWelcomes() {
        if (!mailer.enabled()) return;
        var tenant = tenants.findById(TenantContext.require().id());
        String temple = tenant.map(t -> t.getName()).orElse("the temple");
        String copyTo = tenant.map(t -> t.getNotificationEmail()).orElse(null);   // the temple's own inbox
        jdbc.query("""
                select m.id, m.source, m.member_id, c.first_name, c.email, c.consent_email
                from life_member m join contact c on c.id = m.contact_id
                where m.status = 'ACTIVE' and m.welcome = 'PENDING'""", rs -> {
            UUID id = rs.getObject("id", UUID.class);
            String email = rs.getString("email");
            if (email == null || email.isBlank() || !rs.getBoolean("consent_email")) {
                jdbc.update("update life_member set welcome = 'NOT_SENT' where id = ?", id);
                return;
            }
            String first = rs.getString("first_name") == null || rs.getString("first_name").isBlank() ? "devotee" : rs.getString("first_name").strip();
            boolean byHand = "MANUAL".equals(rs.getString("source"));
            if (mailer.send(email.strip(), "Welcome, ISKCON Life Member", welcome(first, temple, byHand, copyTo, rs.getString("member_id")), copyTo)) {
                jdbc.update("update life_member set welcome = 'SENT', welcomed_at = now() where id = ?", id);
            }
        });
    }

    /**
     * @param byHand  added by an admin, who may not have given the limit: no amount is mentioned
     * @param photoTo where to send the photo for the membership card (the temple's notification email)
     * @param memberId their life member ID, e.g. IS/2026/1023
     */
    String welcome(String first, String temple, boolean byHand, String photoTo, String memberId) {
        String amount = NumberFormat.getCurrencyInstance(Locale.US).format(limit).replace(".00", "");
        String why = byHand
                ? "Thank you for your generous support of " + temple + ". We are delighted to welcome you as an ISKCON Life Member.\n\n"
                : "Thank you for your generous support of " + temple + ". With your contributions now totalling "
                        + amount + " or more, we are delighted to welcome you as an ISKCON Life Member.\n\n";
        String photo = photoTo == null || photoTo.isBlank()
                ? "To prepare your life membership card, please reply to this email with a passport-size photo of yourself.\n\n"
                : "To prepare your life membership card, please email a passport-size photo of yourself to "
                        + photoTo.strip() + ".\n\n";
        String number = memberId == null ? "" : "Your life member ID is " + memberId + ".\n\n";
        return "Hare Krishna " + first + ",\n\n"
                + why
                + number
                + photo
                + "Your kindness helps keep the temple open for everyone who comes to serve and worship. "
                + "May Lord Krishna bless you and your family.\n\n"
                + "With gratitude,\n" + temple + "\n\n"
                + "If you would rather not receive these emails, just reply and let us know.\n";
    }

    public List<Member> list(String q, boolean removed) {
        String like = "%" + (q == null ? "" : q.strip().toLowerCase(Locale.ROOT)) + "%";
        return jdbc.query("""
                select m.*, trim(c.first_name || ' ' || coalesce(c.last_name, '')) as name, c.email, c.phone,
                       coalesce((select sum(amount) from donation d where d.contact_id = c.id and d.status = 'RECORDED'), 0)
                     + coalesce((select sum(amount) from donor_year_total e where e.contact_id = c.id), 0) as total_given
                from life_member m join contact c on c.id = m.contact_id
                where m.status = ?
                  and (lower(c.first_name || ' ' || coalesce(c.last_name, '')) like ? or lower(coalesce(c.email, '')) like ?
                       or coalesce(c.phone, '') like ? or lower(coalesce(m.member_id, '')) like ?)
                order by m.member_since desc, lower(c.first_name)""", (rs, i) -> {
            Timestamp w = rs.getTimestamp("welcomed_at");
            return new Member(rs.getObject("contact_id", UUID.class), rs.getString("member_id"), rs.getString("name"), rs.getString("email"),
                    rs.getString("phone"), rs.getDate("member_since").toLocalDate(), rs.getString("source"),
                    rs.getString("status"), rs.getString("welcome"), w == null ? null : w.toInstant(),
                    rs.getBigDecimal("total_given"), rs.getString("note"), rs.getString("added_by"));
        }, removed ? "REMOVED" : "ACTIVE", like, like, like, like);
    }

    /** Makes a contact a life member by hand. */
    @Transactional
    public void add(UUID contactId, LocalDate since, String note, String by) {
        Integer exists = jdbc.queryForObject("select count(*) from contact where id = ?", Integer.class, contactId);
        if (exists == null || exists == 0) throw new IllegalArgumentException("Unknown contact");
        LocalDate day = since == null ? LocalDate.now(TenantContext.require().zone()) : since;
        int updated = jdbc.update("""
                update life_member set status = 'ACTIVE', removed_by = null, removed_at = null, note = coalesce(?, note)
                where contact_id = ? and status = 'REMOVED'""", note, contactId);
        if (updated > 0) {
            assignIds();
            return;
        }
        int inserted = jdbc.update("""
                insert into life_member (tenant_id, contact_id, member_since, source, note, added_by)
                values (?, ?, ?, 'MANUAL', ?, ?) on conflict do nothing""",
                TenantContext.require().id(), contactId, Date.valueOf(day), note, by);
        if (inserted == 0) throw new IllegalArgumentException("This contact is already a life member.");
        assignIds();
        sendWelcomes();
    }
}
