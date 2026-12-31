package com.sevadesk.donors;

import com.sevadesk.platform.TenantContext;
import org.dhatim.fastexcel.Workbook;
import org.dhatim.fastexcel.Worksheet;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * Every donor as an Excel file, the highest giving in the chosen year first (then total given, then name). A year's
 * giving is its donations in SevaDesk plus any total loaded or archived for it, as on the Donors screen. Text is written as text cells, so a name starting with "=" can't run as a formula.
 */
@RestController
class DonorExport {

    private static final MediaType XLSX =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    private static final double[] WIDTHS = {28, 32, 18, 34, 18, 16, 11, 16, 12, 12, 17, 17, 17, 15, 15};

    /** The Donors screen's rows, with what each donor gave in one year and before it */
    private static final String ROWS = """
            select t.*,
                   coalesce(d.in_year, 0) + coalesce(y.in_year, 0) as in_year,
                   coalesce(d.before_year, 0) + coalesce(y.before_year, 0) as before_year
            from (""" + DonorController.TOTALS + """
                  where g.contact_id is not null or e.contact_id is not null) t
            left join (select contact_id, sum(amount) filter (where donated_at >= ? and donated_at < ?) as in_year,
                              sum(amount) filter (where donated_at < ?) as before_year
                       from donation where status = 'RECORDED' and contact_id is not null group by contact_id) d
                   on d.contact_id = t.id
            left join (select contact_id, sum(amount) filter (where year = ?) as in_year,
                              sum(amount) filter (where year < ?) as before_year
                       from donor_year_total group by contact_id) y on y.contact_id = t.id
            order by in_year desc, t.total desc, t.name, t.id""";

    private final JdbcTemplate jdbc;

    DonorExport(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The years that can be exported, newest first: this year, and every year somebody gave. */
    @GetMapping("/api/donors/export/years")
    @PreAuthorize("hasAnyRole('ADMIN','TREASURER')")
    @Transactional(readOnly = true)
    List<Integer> years() {
        ZoneId zone = TenantContext.require().zone();
        int now = LocalDate.now(zone).getYear();
        return jdbc.queryForList("""
                select y from (
                  select ?::int as y
                  union select extract(year from donated_at at time zone ?)::int from donation
                         where status = 'RECORDED' and contact_id is not null
                  union select year from donor_year_total) years
                where y <= ? order by y desc""", Integer.class, now, zone.getId(), now);
    }

    /** @param year the year to sort by; this year when not given */
    @GetMapping("/api/donors/export")
    @PreAuthorize("hasAnyRole('ADMIN','TREASURER')")
    @Transactional(readOnly = true)
    ResponseEntity<byte[]> export(@RequestParam(required = false) Integer year) throws IOException {
        var temple = TenantContext.require();
        ZoneId zone = temple.zone();
        LocalDate today = LocalDate.now(zone);
        int y = year == null ? today.getYear() : year;
        if (y < 1900 || y > today.getYear()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose this year or an earlier one.");
        }
        Timestamp from = yearStart(y, zone), to = yearStart(y + 1, zone);
        String[] headers = {"Donor", "Email", "Phone", "Address", "City", "State", "ZIP", "Country", "Life member",
                "Donations", "Given in " + y, "Before " + y, "Total given", "First donation",
                "Last donation"};

        var out = new ByteArrayOutputStream();
        try (var book = new Workbook(out, "SevaDesk", "1.0")) {
            Worksheet ws = book.newWorksheet("Donors " + y);
            for (int c = 0; c < headers.length; c++) {
                ws.value(0, c, headers[c]);
                ws.width(c, WIDTHS[c]);
            }
            ws.range(0, 0, 0, headers.length - 1).style().bold().fillColor("FBF3DC").set();
            ws.freezePane(0, 1);

            int[] row = {0};
            jdbc.query(ROWS, rs -> {
                int r = ++row[0];
                String line2 = rs.getString("address2");
                String address = rs.getString("address1");
                if (line2 != null && !line2.isBlank()) address = address == null || address.isBlank() ? line2 : address + ", " + line2;
                text(ws, r, 0, rs.getString("name"));
                text(ws, r, 1, rs.getString("email"));
                text(ws, r, 2, rs.getString("phone"));
                text(ws, r, 3, address);
                text(ws, r, 4, rs.getString("city"));
                text(ws, r, 5, rs.getString("state"));
                text(ws, r, 6, rs.getString("zip"));
                text(ws, r, 7, rs.getString("country"));
                if (rs.getBoolean("life_member")) ws.value(r, 8, "Yes");
                ws.value(r, 9, rs.getLong("gifts"));
                money(ws, r, 10, rs.getBigDecimal("in_year"));
                money(ws, r, 11, rs.getBigDecimal("before_year"));
                money(ws, r, 12, rs.getBigDecimal("total"));
                day(ws, r, 13, rs.getTimestamp("first_gift"), zone);
                day(ws, r, 14, rs.getTimestamp("last_gift"), zone);
            }, DonorController.yearStart(), from, to, from, y, y);
            ws.setAutoFilter(0, 0, row[0], headers.length - 1);
        }
        return ResponseEntity.ok().contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("donors-" + y + ".xlsx").build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(out.toByteArray());
    }

    private static Timestamp yearStart(int year, ZoneId zone) {
        return Timestamp.from(LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant());
    }

    private static void text(Worksheet ws, int r, int c, String v) {
        if (v != null && !v.isBlank()) ws.value(r, c, v.strip());
    }

    private static void money(Worksheet ws, int r, int c, BigDecimal v) {
        ws.value(r, c, v);
        ws.style(r, c).format("#,##0.00").set();
    }

    private static void day(Worksheet ws, int r, int c, Timestamp t, ZoneId zone) {
        if (t == null) return;
        ws.value(r, c, t.toInstant().atZone(zone).toLocalDate());
        ws.style(r, c).format("d mmm yyyy").set();
    }
}
