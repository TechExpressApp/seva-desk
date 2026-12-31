package com.sevadesk.donors;

import com.sevadesk.platform.TenantContext;
import org.dhatim.fastexcel.Workbook;
import org.dhatim.fastexcel.Worksheet;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Every donor as an Excel file, the highest giving this year first (then total given, then name). The figures are the
 * Donors screen's. Text is written as text cells, so a name starting with "=" can't run as a formula.
 */
@RestController
class DonorExport {

    private static final MediaType XLSX =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    private static final double[] WIDTHS = {28, 32, 18, 34, 18, 16, 11, 16, 12, 12, 17, 17, 17, 15, 15};

    private final JdbcTemplate jdbc;

    DonorExport(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/donors/export")
    @PreAuthorize("hasAnyRole('ADMIN','TREASURER')")
    @Transactional(readOnly = true)
    ResponseEntity<byte[]> export() throws IOException {
        var temple = TenantContext.require();
        ZoneId zone = temple.zone();
        LocalDate today = LocalDate.now(zone);
        String[] headers = {"Donor", "Email", "Phone", "Address", "City", "State", "ZIP", "Country", "Life member",
                "Donations", "This year (" + today.getYear() + ")", "Earlier years", "Total given", "First donation",
                "Last donation"};

        var out = new ByteArrayOutputStream();
        try (var book = new Workbook(out, "SevaDesk", "1.0")) {
            Worksheet ws = book.newWorksheet("Donors " + today.getYear());
            for (int c = 0; c < headers.length; c++) {
                ws.value(0, c, headers[c]);
                ws.width(c, WIDTHS[c]);
            }
            ws.range(0, 0, 0, headers.length - 1).style().bold().fillColor("FBF3DC").set();
            ws.freezePane(0, 1);

            int[] row = {0};
            jdbc.query(DonorController.TOTALS + " where g.contact_id is not null or e.contact_id is not null"
                    + " order by this_year desc, total desc, name, c.id", rs -> {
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
                money(ws, r, 10, rs.getBigDecimal("this_year"));
                money(ws, r, 11, rs.getBigDecimal("earlier"));
                money(ws, r, 12, rs.getBigDecimal("total"));
                day(ws, r, 13, rs.getTimestamp("first_gift"), zone);
                day(ws, r, 14, rs.getTimestamp("last_gift"), zone);
            }, DonorController.yearStart());
            ws.setAutoFilter(0, 0, row[0], headers.length - 1);
        }
        return ResponseEntity.ok().contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("donors-" + today + ".xlsx").build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(out.toByteArray());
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
