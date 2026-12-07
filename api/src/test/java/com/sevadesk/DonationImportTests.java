package com.sevadesk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sevadesk.platform.AppUser;
import com.sevadesk.platform.AppUserRepository;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Admins and treasurers record many donations at once from the CSV template: preview first, then import. */
class DonationImportTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;

    String treasurer;
    String frontDesk;

    @BeforeEach
    void setUp() throws Exception {
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        TenantContext.runAs(t.toRef(), () -> {
            for (var u : List.of(new String[]{"dimport-treasurer@test.local", "TREASURER"},
                    new String[]{"dimport-desk@test.local", "FRONT_DESK"})) {
                if (users.findByEmailIgnoreCase(u[0]).isEmpty()) {
                    users.save(new AppUser(u[0], encoder.encode("test-password-1"), "Tester", List.of(u[1])));
                }
            }
        });
        treasurer = login("dimport-treasurer@test.local");
        frontDesk = login("dimport-desk@test.local");
    }

    @Test
    void previewThenImportRecordsEachDonationWithAReceiptAndSkipsRepeats() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String email = "donor-" + tag + "@example.com";
        String newFund = "Book Distribution " + tag;
        String csv = String.join("\r\n",
                "Date *,Amount *,Fund *,Payment mode *,Reference,Donor first name,Donor last name,Donor email,Donor phone,Notes,Batch",
                "2026-11-29,$1,001.50,Sunday Feast,Check,1042,Madhava,Imp" + tag + "," + email + ",,\"Birthday, son\",A",
                "11/30/2026,51,general,cash,BOX-" + tag + ",,,,,,A",                      // anonymous; fund name in any case
                "11/30/2026,51,general,cash,BOX-" + tag + ",,,,,,A",                      // a second, identical gift
                "2026-12-01,108,\"" + newFund + "\",Zelle,ZL-" + tag + ",Madhava,Imp" + tag + "," + email + ",,,A",
                "2026-12-01,11,Temple Maintenance,Online,pi_" + tag + ",,,,,,A",
                "2026-12-01,11,Temple Maintenance,Online,pi_" + tag + ",,,,,,A",        // one Stripe payment is one gift
                "2026-12-02,abc,General,Cash,,,,,,,A",
                "2026-12-02,10,General,Bitcoin,,,,,,,A",
                "2099-01-01,10,General,Cash,,,,,,,A") + "\r\n";
        // the amount above has a comma, so it must be quoted in a real CSV
        csv = csv.replace("$1,001.50", "\"$1,001.50\"");

        JsonNode preview = upload(csv, false, treasurer, 200);
        assertThat(preview.get("rows").asInt()).isEqualTo(9);
        assertThat(preview.get("recorded").asInt()).isEqualTo(5);          // both cash gifts, one online payment
        assertThat(new BigDecimal(preview.get("total").asText())).isEqualByComparingTo("1222.50");
        assertThat(preview.get("newContacts").asInt()).isEqualTo(1);
        assertThat(preview.get("newFunds").get(0).asText()).isEqualTo(newFund);
        assertThat(preview.get("duplicates").asInt()).isEqualTo(1);
        assertThat(preview.get("skipped").asInt()).isEqualTo(3);
        assertThat(preview.get("problems").get(0).get("row").asInt()).isEqualTo(8);
        assertThat(preview.get("problems").get(0).get("message").asText()).contains("not a number");
        assertThat(preview.get("problems").get(1).get("message").asText()).contains("Bitcoin");
        assertThat(preview.get("problems").get(2).get("message").asText()).contains("future");
        assertThat(preview.get("ignoredColumns").get(0).asText()).isEqualTo("Batch");
        assertThat(donationsBy(email)).isZero();                              // a preview saves nothing
        assertThat(fundCount(newFund)).isZero();

        JsonNode saved = upload(csv, true, treasurer, 200);
        assertThat(saved.get("saved").asBoolean()).isTrue();
        assertThat(saved.get("recorded").asInt()).isEqualTo(5);
        assertThat(donationsBy(email)).isEqualTo(2);
        assertThat(fundCount(newFund)).isEqualTo(1);
        var check = somersetSql().queryForMap("""
                select d.amount, d.payment_mode, d.reference, d.notes, d.receipt_no, f.name fund,
                       to_char(d.donated_at at time zone 'America/New_York', 'YYYY-MM-DD') as donated_day
                from donation d join fund f on f.id = d.fund_id join contact c on c.id = d.contact_id
                where c.email = ? and d.payment_mode = 'CHEQUE'""", email);
        assertThat((BigDecimal) check.get("amount")).isEqualByComparingTo("1001.50");
        assertThat(check.get("reference")).isEqualTo("1042");
        assertThat(check.get("notes")).isEqualTo("Birthday, son");
        assertThat(check.get("fund")).isEqualTo("Sunday Feast");
        assertThat(check.get("donated_day")).isEqualTo("2026-11-29");
        assertThat((String) check.get("receipt_no")).startsWith("ISK/");

        // uploading the same file again records nothing new
        JsonNode again = upload(csv, false, treasurer, 200);
        assertThat(again.get("recorded").asInt()).isZero();
        assertThat(again.get("duplicates").asInt()).isEqualTo(6);
    }

    @Test
    void onlyAdminsAndTreasurersImportAndBadFilesAreExplained() throws Exception {
        upload("Date,Amount,Fund,Payment mode\n2026-12-01,5,General,Cash\n", false, frontDesk, 403);
        var template = mvc.perform(get("/api/donations/import/template").with(host(SITE))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + treasurer)).andReturn().getResponse();
        assertThat(template.getStatus()).isEqualTo(200);
        assertThat(template.getContentAsString(StandardCharsets.UTF_8))
                .contains("Date *,Amount *,Fund *,Payment mode *,Reference,Donor first name");
        assertThat(upload("Name,Amount\nA,5\n", false, treasurer, 400).get("detail").asText())
                .contains("Missing: Date, Fund, Payment mode");
        assertThat(upload("Date,Amount,Fund,Payment mode\n", false, treasurer, 400).get("detail").asText())
                .contains("no donations");
    }

    private JsonNode upload(String csv, boolean save, String token, int expected) throws Exception {
        var file = new MockMultipartFile("file", "donations.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        var res = mvc.perform(multipart("/api/donations/import").file(file).param("save", String.valueOf(save)).with(host(SITE))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn().getResponse();
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(expected);
        String body = res.getContentAsString(StandardCharsets.UTF_8);
        return body.isBlank() ? null : json.readTree(body);
    }

    private int donationsBy(String email) {
        return somersetSql().queryForObject("""
                select count(*) from donation d join contact c on c.id = d.contact_id where lower(c.email) = lower(?)""",
                Integer.class, email);
    }

    private int fundCount(String name) {
        return somersetSql().queryForObject("select count(*) from fund where name = ?", Integer.class, name);
    }

    private String login(String email) throws Exception {
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"test-password-1\"}".formatted(email))).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(200);
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        return c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }
}
