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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The dashboard: carry forward balance (entered by an administrator), this year's donations by fund and expenses by
 * category, the remaining balance, and fixed assets. Administrators and treasurers see it; only administrators edit.
 */
class DashboardTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;

    String admin;
    String treasurer;
    String frontDesk;

    @BeforeEach
    void setUp() throws Exception {
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        TenantContext.runAs(t.toRef(), () -> {
            for (var u : List.of(new String[]{"dash-admin@test.local", "ADMIN"},
                    new String[]{"dash-treasurer@test.local", "TREASURER"},
                    new String[]{"dash-desk@test.local", "FRONT_DESK"})) {
                if (users.findByEmailIgnoreCase(u[0]).isEmpty()) {
                    users.save(new AppUser(u[0], encoder.encode("test-password-1"), "Tester", List.of(u[1])));
                }
            }
        });
        admin = login("dash-admin@test.local");
        treasurer = login("dash-treasurer@test.local");
        frontDesk = login("dash-desk@test.local");
    }

    @Test
    void theYearAddsUpAndOnlyAdminsEditTheEnteredFigures() throws Exception {
        String year = String.valueOf(LocalDate.now(ZoneId.of("America/New_York")).getYear());
        JsonNode before = summary(treasurer);
        assertThat(before.get("year").asText()).isEqualTo(year);
        assertThat(before.get("yearStart").asText()).isEqualTo(year + "-01-01");

        // carry forward: administrators only
        call(put("/api/dashboard/carry-forward"), treasurer, "{\"amount\":1000}", 403);
        call(put("/api/dashboard/carry-forward"), admin, "{\"amount\":138627.65}", 204);

        // a donation and an expense this year
        String fundId = somersetSql().queryForObject("select id::text from fund where name = 'General'", String.class);
        call(post("/api/donations"), admin, "{\"fundId\":\"" + fundId + "\",\"amount\":250,\"paymentMode\":\"CASH\"}", 201);
        String contactId = read(call(post("/api/contacts"), admin,
                "{\"firstName\":\"Dash\",\"lastName\":\"Payer " + UUID.randomUUID().toString().substring(0, 6) + "\"}", 201))
                .get("id").asText();
        call(post("/api/expenses"), admin, """
                {"contactId":"%s","spentOn":"%s","amount":40,"category":"RENT"}""".formatted(contactId, LocalDate.now(ZoneId.of("America/New_York"))), 201);

        JsonNode after = summary(treasurer);
        assertThat(after.get("carryForward").decimalValue()).isEqualByComparingTo("138627.65");
        assertThat(after.get("donations").decimalValue().subtract(before.get("donations").decimalValue()))
                .isEqualByComparingTo("250");
        assertThat(after.get("expenses").decimalValue().subtract(before.get("expenses").decimalValue()))
                .isEqualByComparingTo("40");
        assertThat(after.get("remainingBalance").decimalValue()).isEqualByComparingTo(
                new BigDecimal("138627.65").add(after.get("donations").decimalValue()).subtract(after.get("expenses").decimalValue()));
        assertThat(after.get("donationsByFund").toString()).contains("\"name\":\"General\"");
        assertThat(after.get("expensesByCategory").toString()).contains("\"name\":\"Rent\"");

        // fixed assets: listed and totalled, separate from the remaining balance
        call(post("/api/dashboard/assets"), treasurer, "{\"name\":\"Van\",\"value\":30000}", 403);
        String assetId = read(call(post("/api/dashboard/assets"), admin,
                "{\"name\":\"Temple van\",\"value\":30000,\"notes\":\"2019 Ford\"}", 201)).get("id").asText();
        call(put("/api/dashboard/assets/" + assetId), admin, "{\"name\":\"Temple van\",\"value\":28000}", 200);
        call(post("/api/dashboard/assets"), admin, "{\"name\":\"\",\"value\":-1}", 400);
        JsonNode withAsset = summary(admin);
        assertThat(withAsset.get("fixedAssets").decimalValue().subtract(after.get("fixedAssets").decimalValue()))
                .isEqualByComparingTo("28000");
        assertThat(withAsset.get("assets").toString()).contains("Temple van");
        assertThat(withAsset.get("remainingBalance").decimalValue()).isEqualByComparingTo(after.get("remainingBalance").decimalValue());

        call(delete("/api/dashboard/assets/" + assetId), treasurer, null, 403);
        call(delete("/api/dashboard/assets/" + assetId), admin, null, 204);

        // clearing the carry forward
        call(put("/api/dashboard/carry-forward"), admin, "{\"amount\":null}", 204);
        assertThat(summary(admin).get("carryForward").isNull()).isTrue();
    }

    @Test
    void liabilitiesAreListedAndTotalledAndOnlyAdminsEditThem() throws Exception {
        JsonNode before = summary(treasurer);
        call(post("/api/dashboard/liabilities"), treasurer, "{\"name\":\"Mortgage\",\"amount\":1}", 403);
        String id = read(call(post("/api/dashboard/liabilities"), admin,
                "{\"name\":\"Temple mortgage\",\"amount\":500000,\"notes\":\"Until 2045\"}", 201)).get("id").asText();
        call(put("/api/dashboard/liabilities/" + id), admin, "{\"name\":\"Temple mortgage\",\"amount\":499000.50}", 200);
        call(put("/api/dashboard/liabilities/" + UUID.randomUUID()), admin, "{\"name\":\"X\",\"amount\":1}", 404);
        call(post("/api/dashboard/liabilities"), admin, "{\"name\":\"\",\"amount\":5}", 400);
        call(post("/api/dashboard/liabilities"), admin, "{\"name\":\"Loan\",\"amount\":-1}", 400);

        JsonNode after = summary(treasurer);
        assertThat(after.get("totalLiabilities").decimalValue().subtract(before.get("totalLiabilities").decimalValue()))
                .isEqualByComparingTo("499000.50");
        assertThat(after.get("liabilities").toString()).contains("Temple mortgage");
        for (String same : List.of("remainingBalance", "fixedAssets")) {
            assertThat(after.get(same).decimalValue()).isEqualByComparingTo(before.get(same).decimalValue());
        }
        // another temple doesn't see it
        assertThat(templeSql("radhagovinda").queryForObject("select count(*) from liability where id = ?::uuid", Long.class, id)).isZero();

        call(delete("/api/dashboard/liabilities/" + id), treasurer, null, 403);
        call(delete("/api/dashboard/liabilities/" + id), admin, null, 204);
        assertThat(summary(admin).get("liabilities").toString()).doesNotContain(id);
    }

    @Test
    void frontDeskNoLongerSeesTheDashboard() throws Exception {
        call(get("/api/dashboard/summary"), frontDesk, null, 403);
        call(put("/api/dashboard/carry-forward"), frontDesk, "{\"amount\":1}", 403);
    }

    private JsonNode summary(String token) throws Exception {
        return read(call(get("/api/dashboard/summary"), token, null, 200));
    }

    private MockHttpServletResponse call(MockHttpServletRequestBuilder req, String token, String body, int expected) throws Exception {
        req = req.with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (body != null) req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        var res = mvc.perform(req).andReturn().getResponse();
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(expected);
        return res;
    }

    private JsonNode read(MockHttpServletResponse res) throws Exception {
        return json.readTree(res.getContentAsString(StandardCharsets.UTF_8));
    }

    private String login(String email) throws Exception {
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"test-password-1\"}".formatted(email))).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(200);
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        return c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }
}
