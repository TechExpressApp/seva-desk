package com.sevadesk;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sevadesk.platform.AppUser;
import com.sevadesk.platform.AppUserRepository;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.dhatim.fastexcel.reader.ReadableWorkbook;
import org.dhatim.fastexcel.reader.Row;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Year;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** The Donors page's Excel export: every donor, the highest giving this year first. */
class DonorExportTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;

    @Test
    void everyDonorIsExportedByThisYearsGiving() throws Exception {
        String admin = login("export-admin@test.local", "ADMIN");
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String fund = json.readTree(call(get("/api/funds"), admin, 200).getContentAsString()).get(0).get("id").asText();
        String now = Instant.now().minusSeconds(5).toString();
        int lastYear = templeToday().getYear() - 1;
        give(admin, fund, "=Small" + tag, 10, now);
        give(admin, fund, "Big" + tag, 9000, now);
        give(admin, fund, "Past" + tag, 99999, lastYear + "-06-15T16:00:00Z");
        somersetSql().update("""
                update contact set city = 'Somerset', custom_fields = custom_fields || '{"addressLine1":"12 Main St","zip":"08873"}'::jsonb
                where first_name = ?""", "Big" + tag);

        var res = call(get("/api/donors/export"), login("export-treasurer@test.local", "TREASURER"), 200);
        assertThat(res.getHeader(HttpHeaders.CONTENT_DISPOSITION)).contains("attachment").contains(".xlsx");
        List<Row> rows;
        try (var book = new ReadableWorkbook(new ByteArrayInputStream(res.getContentAsByteArray()))) {
            rows = book.getFirstSheet().read();
        }
        assertThat(rows.getFirst().getCellText(0)).isEqualTo("Donor");
        assertThat(rows.getFirst().getCellText(10)).isEqualTo("Given in " + templeToday().getYear());
        var donors = rows.subList(1, rows.size());
        long total = json.readTree(call(get("/api/donors"), admin, 200).getContentAsString()).get("totalDonors").asLong();
        assertThat(donors).hasSize((int) total);
        assertThat(donors.stream().map(r -> r.getCellAsNumber(10).orElseThrow()).toList())
                .isSortedAccordingTo(Comparator.<BigDecimal>reverseOrder());

        var names = donors.stream().map(r -> r.getCellText(0)).toList();
        int big = names.indexOf("Big" + tag + " Donor"), small = names.indexOf("=Small" + tag + " Donor"),
                past = names.indexOf("Past" + tag + " Donor");
        assertThat(big).isNotNegative().isLessThan(small);
        assertThat(small).isLessThan(past);
        var b = donors.get(big);
        assertThat(b.getCellText(3)).isEqualTo("12 Main St");
        assertThat(b.getCellText(4)).isEqualTo("Somerset");
        assertThat(b.getCellText(6)).isEqualTo("08873");
        assertThat(b.getCellAsNumber(12).orElseThrow()).isEqualByComparingTo("9000");
        assertThat(donors.get(past).getCellAsNumber(10).orElseThrow()).isEqualByComparingTo("0");
        assertThat(donors.get(past).getCellAsDate(14).orElseThrow().toLocalDate()).isEqualTo(LocalDate.of(lastYear, 6, 15));
    }

    @Test
    void anotherYearSortsByWhatWasGivenThen() throws Exception {
        String admin = login("export-admin@test.local", "ADMIN");
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String fund = json.readTree(call(get("/api/funds"), admin, 200).getContentAsString()).get(0).get("id").asText();
        int year = templeToday().getYear() - 2;
        give(admin, fund, "Now" + tag, 5000, Instant.now().minusSeconds(5).toString());
        give(admin, fund, "Now" + tag, 7, (year - 1) + "-06-15T16:00:00Z");
        give(admin, fund, "Then" + tag, 60, year + "-06-15T16:00:00Z");
        // New Year's Eve at 11 PM in New Jersey is already the next year in UTC: it belongs to the old year
        give(admin, fund, "Then" + tag, 5, (year + 1) + "-01-01T04:00:00Z");
        // a total loaded for that year counts too
        assertThat(somersetSql().update("""
                insert into donor_year_total (tenant_id, contact_id, year, amount, source)
                select tenant_id, id, ?, 100, 'IMPORT' from contact where first_name = ?""", year, "Then" + tag)).isEqualTo(1);

        var years = json.readTree(call(get("/api/donors/export/years"), admin, 200).getContentAsString());
        assertThat(years.get(0).asInt()).isEqualTo(templeToday().getYear());
        assertThat(years.toString()).contains("" + year, "" + (year - 1));

        var res = call(get("/api/donors/export").param("year", "" + year), admin, 200);
        assertThat(res.getHeader(HttpHeaders.CONTENT_DISPOSITION)).contains("donors-" + year + ".xlsx");
        List<Row> rows;
        try (var book = new ReadableWorkbook(new ByteArrayInputStream(res.getContentAsByteArray()))) {
            rows = book.getFirstSheet().read();
        }
        assertThat(rows.getFirst().getCellText(10)).isEqualTo("Given in " + year);
        assertThat(rows.getFirst().getCellText(11)).isEqualTo("Before " + year);
        var names = rows.stream().map(r -> r.getCellText(0)).toList();
        int then = names.indexOf("Then" + tag + " Donor"), now = names.indexOf("Now" + tag + " Donor");
        assertThat(then).isPositive().isLessThan(now);
        assertThat(rows.get(then).getCellAsNumber(10).orElseThrow()).isEqualByComparingTo("165");
        assertThat(rows.get(now).getCellAsNumber(10).orElseThrow()).isEqualByComparingTo("0");
        assertThat(rows.get(now).getCellAsNumber(11).orElseThrow()).isEqualByComparingTo("7");
        assertThat(rows.get(now).getCellAsNumber(12).orElseThrow()).isEqualByComparingTo("5007");

        call(get("/api/donors/export").param("year", "" + (templeToday().getYear() + 1)), admin, 400);
    }

    @Test
    void onlyAdministratorsAndTreasurersCanExport() throws Exception {
        call(get("/api/donors/export"), login("export-desk@test.local", "FRONT_DESK"), 403);
        call(get("/api/donors/export/years"), login("export-desk@test.local", "FRONT_DESK"), 403);
        assertThat(mvc.perform(get("/api/donors/export").with(host(SITE))).andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    private void give(String token, String fund, String first, int amount, String at) throws Exception {
        call(post("/api/donations").contentType(MediaType.APPLICATION_JSON).content("""
                {"fundId":"%s","amount":%d,"paymentMode":"CASH","donorFirstName":"%s","donorLastName":"Donor","donatedAt":"%s"}"""
                .formatted(fund, amount, first, at)), token, 201);
    }

    private MockHttpServletResponse call(MockHttpServletRequestBuilder req, String token, int expected) throws Exception {
        var res = mvc.perform(req.with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn().getResponse();
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(expected);
        return res;
    }

    private String login(String email, String role) throws Exception {
        TenantContext.runAs(tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow().toRef(), () -> {
            if (users.findByEmailIgnoreCase(email).isEmpty()) {
                users.save(new AppUser(email, encoder.encode("test-password-1"), "Tester", List.of(role)));
            }
        });
        String c = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"test-password-1\"}".formatted(email))).andReturn().getResponse()
                .getHeader(HttpHeaders.SET_COOKIE);
        return c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }
}
