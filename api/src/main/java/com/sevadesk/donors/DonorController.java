package com.sevadesk.donors;

import com.sevadesk.platform.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Total giving per person. Every donation linked to a contact counts; voided donations and anonymous gifts don't.
 * Row-level security limits all queries to the current temple.
 */
@RestController
@RequestMapping("/api/donors")
@PreAuthorize("hasAnyRole('ADMIN','TREASURER')")
class DonorController {

    /**
     * @param total   everything given: donations in SevaDesk plus earlier-year totals (loaded or archived)
     * @param earlier the part of total from earlier-year totals
     * @param gifts   donations in SevaDesk plus the number of gifts known for earlier years
     */
    record DonorTotal(UUID contactId, String name, String email, String phone, long gifts, BigDecimal total,
                      BigDecimal thisYear, Instant firstGift, Instant lastGift, BigDecimal earlier,
                      boolean lifeMember) {}

    record DonorPage(List<DonorTotal> content, long totalDonors, BigDecimal grandTotal) {}

    /** Donations still in SevaDesk and earlier-year totals, per contact (one parameter: the start of this year). */
    private static final String GIVING = """
            with g as (
              select contact_id, count(*) as gifts, sum(amount) as total,
                     coalesce(sum(amount) filter (where donated_at >= ?), 0) as this_year,
                     min(donated_at) as first_gift, max(donated_at) as last_gift
              from donation where status = 'RECORDED' and contact_id is not null group by contact_id
            ), e as (
              select contact_id, sum(amount) as total, sum(coalesce(gifts, 0)) as gifts
              from donor_year_total group by contact_id
            )
            """;

    /** Also used by {@link DonorExport}, which shows the address too. */
    static final String TOTALS = GIVING + """
            select c.id, trim(c.first_name || ' ' || coalesce(c.last_name, '')) as name, c.email, c.phone,
                   coalesce(g.gifts, 0) + coalesce(e.gifts, 0) as gifts,
                   coalesce(g.total, 0) + coalesce(e.total, 0) as total,
                   coalesce(g.this_year, 0) as this_year, g.first_gift, g.last_gift,
                   coalesce(e.total, 0) as earlier, c.city,
                   c.custom_fields ->> 'addressLine1' as address1, c.custom_fields ->> 'addressLine2' as address2,
                   c.custom_fields ->> 'state' as state, c.custom_fields ->> 'zip' as zip,
                   c.custom_fields ->> 'country' as country,
                   exists (select 1 from life_member m where m.contact_id = c.id and m.status = 'ACTIVE') as life_member
            from contact c
            left join g on g.contact_id = c.id
            left join e on e.contact_id = c.id
            """;

    private final JdbcTemplate jdbc;

    DonorController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Donors with their totals, biggest givers first. Search by name, email or phone. */
    @GetMapping
    @Transactional(readOnly = true)
    DonorPage list(@RequestParam(defaultValue = "") String q,
                   @RequestParam(defaultValue = "0") int page,
                   @RequestParam(defaultValue = "25") int size,
                   @RequestParam(defaultValue = "total") String sort,
                   @RequestParam(defaultValue = "desc") String dir) {
        int limit = Math.min(Math.max(size, 1), 100);
        String like = "%" + q.strip().toLowerCase(Locale.ROOT) + "%";
        String where = """
                where (g.contact_id is not null or e.contact_id is not null)
                  and (? = '%%' or lower(c.first_name || ' ' || coalesce(c.last_name, '')) like ?
                       or lower(coalesce(c.email, '')) like ? or coalesce(c.phone, '') like ?)
                """;
        var rows = jdbc.query(TOTALS + where + " order by " + orderBy(sort, dir) + " limit ? offset ?",
                this::row, yearStart(), like, like, like, like, limit, (long) Math.max(page, 0) * limit);

        var summary = jdbc.queryForMap(GIVING + """
                select count(*) as donors, coalesce(sum(coalesce(g.total, 0) + coalesce(e.total, 0)), 0) as grand_total
                from contact c
                left join g on g.contact_id = c.id
                left join e on e.contact_id = c.id
                """ + where, yearStart(), like, like, like, like);
        return new DonorPage(rows, ((Number) summary.get("donors")).longValue(), (BigDecimal) summary.get("grand_total"));
    }

    /** One person's giving, for the contact screen. Zeroes if they haven't given yet. */
    @GetMapping("/{contactId}")
    @Transactional(readOnly = true)
    DonorTotal summary(@PathVariable UUID contactId) {
        var rows = jdbc.query(TOTALS + " where c.id = ? and (g.contact_id is not null or e.contact_id is not null)",
                this::row, yearStart(), contactId);
        return rows.isEmpty()
                ? new DonorTotal(contactId, null, null, null, 0, BigDecimal.ZERO, BigDecimal.ZERO, null, null, BigDecimal.ZERO, false)
                : rows.get(0);
    }

    /**
     * ORDER BY for a column of the Donors screen. Only these fixed expressions can reach the SQL, never the request
     * text. Empty values (no email, no gift this year) sort last either way; ties go by name so pages don't shuffle.
     */
    static String orderBy(String sort, String dir) {
        String direction = "asc".equalsIgnoreCase(dir) ? "asc" : "desc";
        String column = switch (sort) {
            case "name" -> "lower(trim(c.first_name || ' ' || coalesce(c.last_name, '')))";
            case "email" -> "lower(nullif(c.email, ''))";
            case "phone" -> "nullif(regexp_replace(coalesce(c.phone, ''), '[^0-9]', '', 'g'), '')";
            case "gifts" -> "gifts";
            case "thisYear" -> "this_year";
            case "firstGift" -> "first_gift";
            case "lastGift", "recent" -> "last_gift";
            default -> "total";
        };
        String nameTieBreak = "lower(trim(c.first_name || ' ' || coalesce(c.last_name, ''))) asc, c.id";
        return column + " " + direction + " nulls last, " + nameTieBreak;
    }

    /** 1 January of the current year in the temple's time zone. */
    static Timestamp yearStart() {
        var zone = TenantContext.require().zone();
        return Timestamp.from(LocalDate.now(zone).withDayOfYear(1).atStartOfDay(zone).toInstant());
    }

    private DonorTotal row(ResultSet rs, int i) throws SQLException {
        return new DonorTotal(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("email"),
                rs.getString("phone"), rs.getLong("gifts"), rs.getBigDecimal("total"), rs.getBigDecimal("this_year"),
                instant(rs.getTimestamp("first_gift")), instant(rs.getTimestamp("last_gift")), rs.getBigDecimal("earlier"), rs.getBoolean("life_member"));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
