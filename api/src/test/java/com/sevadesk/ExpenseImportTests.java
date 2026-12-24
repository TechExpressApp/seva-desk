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

/** Admins and treasurers record many expenses at once from the CSV template, each linked to the contact responsible (who paid). */
class ExpenseImportTests extends PostgresTestBase {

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
            for (var u : List.of(new String[]{"eimport-treasurer@test.local", "TREASURER"},
                    new String[]{"eimport-desk@test.local", "FRONT_DESK"})) {
                if (users.findByEmailIgnoreCase(u[0]).isEmpty()) {
                    users.save(new AppUser(u[0], encoder.encode("test-password-1"), "Tester", List.of(u[1])));
                }
            }
        });
        treasurer = login("eimport-treasurer@test.local");
        frontDesk = login("eimport-desk@test.local");
    }

    @Test
    void previewThenImportLinksEachExpenseToAContactAndSkipsRepeats() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String email = "spender-" + tag + "@example.com";
        String existingPhone = "732555" + String.format("%04d", Math.abs(tag.hashCode()) % 10000);
        somersetSql().update("insert into contact (id, tenant_id, first_name, last_name, phone) "
                + "select gen_random_uuid(), id, 'Existing', 'Florist" + tag + "', ? from tenant where slug = 'iskconsomerset'",
                existingPhone);

        String csv = String.join("\r\n",
                "Date *,Amount *,Purpose *,Category *,Paid by first name,Paid by last name,Paid by email,Paid by phone,Notes,Batch",
                "2026-11-29,\"$1,250.00\",Building Maintenance,Utilities,Ace Roofing " + tag + ",," + email + ",,\"Roof, east side\",A",
                "11/30/2026,-45.10,grocery,prasadam,Ace Roofing " + tag + ",," + email + ",,,A",       // bank debit sign; case
                "11/30/2026,-45.10,grocery,prasadam,Ace Roofing " + tag + ",," + email + ",,,A",       // a second identical payment
                "2026-12-01,60,Flowers,Maintenance and Repairs,Someone,Else," + "," + existingPhone + ",,A",            // matched by phone; alias
                "2026-12-02,10,Travel,Misc,Ace,,,,,A",                                              // unknown purpose
                "2026-12-02,10,Other,Misc,,,,,,A",                                             // nobody paid
                "2026-12-02,10,Other,Party,Ace,,,,,A",                                         // unknown category
                "2099-01-01,10,Other,Misc,Ace,,,,,A") + "\r\n";

        JsonNode preview = upload(csv, false, treasurer, 200);
        assertThat(preview.get("rows").asInt()).isEqualTo(8);
        assertThat(preview.get("recorded").asInt()).isEqualTo(4);
        assertThat(new BigDecimal(preview.get("total").asText())).isEqualByComparingTo("1400.20");
        assertThat(preview.get("newContacts").asInt()).isEqualTo(1);
        assertThat(preview.get("skipped").asInt()).isEqualTo(4);
        assertThat(preview.get("problems").get(0).get("row").asInt()).isEqualTo(6);
        assertThat(preview.get("problems").get(0).get("message").asText()).contains("Travel").contains("Deity Worship");
        assertThat(preview.get("problems").get(1).get("message").asText()).contains("Who paid");
        assertThat(preview.get("problems").get(2).get("message").asText()).contains("Party").contains("Guest Expenses");
        assertThat(preview.get("problems").get(3).get("message").asText()).contains("future");
        assertThat(preview.get("ignoredColumns").get(0).asText()).isEqualTo("Batch");
        assertThat(expensesPaidTo(email)).isZero();                           // a preview saves nothing

        JsonNode saved = upload(csv, true, treasurer, 200);
        assertThat(saved.get("saved").asBoolean()).isTrue();
        assertThat(saved.get("recorded").asInt()).isEqualTo(4);
        assertThat(expensesPaidTo(email)).isEqualTo(3);
        var roof = somersetSql().queryForMap("""
                select e.amount, e.purpose, e.category, e.notes, e.spent_on::text spent_on, c.first_name, c.last_name
                from expense e join contact c on c.id = e.contact_id
                where c.email = ? and e.purpose = 'BUILDING_MAINTENANCE'""", email);
        assertThat((BigDecimal) roof.get("amount")).isEqualByComparingTo("1250.00");
        assertThat(roof.get("notes")).isEqualTo("Roof, east side");
        assertThat(roof.get("spent_on")).isEqualTo("2026-11-29");
        assertThat(roof.get("first_name")).isEqualTo("Ace Roofing " + tag);
        assertThat(roof.get("category")).isEqualTo("UTILITIES");
        var flowers = somersetSql().queryForMap("""
                select e.purpose, e.category, c.first_name from expense e join contact c on c.id = e.contact_id
                where c.phone = ?""", existingPhone);
        assertThat(flowers.get("purpose")).isEqualTo("DEITY_WORSHIP");
        assertThat(flowers.get("category")).isEqualTo("MAINTENANCE_REPAIRS");
        assertThat(flowers.get("first_name")).isEqualTo("Existing");          // linked to the existing contact

        // uploading the same file again records nothing new
        JsonNode again = upload(csv, false, treasurer, 200);
        assertThat(again.get("recorded").asInt()).isZero();
        assertThat(again.get("duplicates").asInt()).isEqualTo(4);
    }

    @Test
    void onlyAdminsAndTreasurersImportAndBadFilesAreExplained() throws Exception {
        upload("Date,Amount,Purpose,Category,Paid by\n2026-12-01,5,Other,Misc,Ace\n", false, frontDesk, 403);
        var template = mvc.perform(get("/api/expenses/import/template").with(host(SITE))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + treasurer)).andReturn().getResponse();
        assertThat(template.getStatus()).isEqualTo(200);
        assertThat(template.getContentAsString(StandardCharsets.UTF_8))
                .contains("Date *,Amount *,Purpose *,Category *,Paid by first name,Paid by last name,Paid by email,Paid by phone,Notes");
        assertThat(upload("Name,Amount\nA,5\n", false, treasurer, 400).get("detail").asText())
                .contains("Missing: Date, Purpose, Category");
        assertThat(upload("Date,Amount,Purpose,Category\n2026-12-01,5,Other,Misc\n", false, treasurer, 400).get("detail").asText())
                .contains("person responsible");
        assertThat(upload("Date,Amount,Purpose,Category,Responsible\n", false, treasurer, 400).get("detail").asText())
                .contains("no expenses");
    }

    private JsonNode upload(String csv, boolean save, String token, int expected) throws Exception {
        var file = new MockMultipartFile("file", "expenses.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        var res = mvc.perform(multipart("/api/expenses/import").file(file).param("save", String.valueOf(save)).with(host(SITE))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn().getResponse();
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(expected);
        String body = res.getContentAsString(StandardCharsets.UTF_8);
        return body.isBlank() ? null : json.readTree(body);
    }

    private int expensesPaidTo(String email) {
        return somersetSql().queryForObject("""
                select count(*) from expense e join contact c on c.id = e.contact_id where lower(c.email) = lower(?)""",
                Integer.class, email);
    }

    private String login(String email) throws Exception {
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"test-password-1\"}".formatted(email))).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(200);
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        return c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }
}
