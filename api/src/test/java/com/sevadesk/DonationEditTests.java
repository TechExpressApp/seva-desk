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

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Administrators correct a recorded donation; the receipt number stays. */
class DonationEditTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;

    String admin;
    String treasurer;

    @BeforeEach
    void setUp() throws Exception {
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        TenantContext.runAs(t.toRef(), () -> {
            for (var u : List.of(new String[]{"dedit-admin@test.local", "ADMIN"},
                    new String[]{"dedit-treasurer@test.local", "TREASURER"})) {
                if (users.findByEmailIgnoreCase(u[0]).isEmpty()) {
                    users.save(new AppUser(u[0], encoder.encode("test-password-1"), "Tester", List.of(u[1])));
                }
            }
        });
        admin = login("dedit-admin@test.local");
        treasurer = login("dedit-treasurer@test.local");
    }

    @Test
    void anAdminCorrectsADonationAndTheReceiptStays() throws Exception {
        JsonNode funds = read(call(get("/api/funds"), admin, 200));
        String fund = funds.get(0).get("id").asText();
        String otherFund = funds.get(funds.size() > 1 ? 1 : 0).get("id").asText();
        String tag = UUID.randomUUID().toString().substring(0, 8);
        JsonNode d = read(call(json(post("/api/donations"), """
                {"fundId":"%s","amount":51,"paymentMode":"CASH","donatedAt":"2026-03-10T17:00:00Z",
                 "donorFirstName":"Edit","donorLastName":"Me%s"}""".formatted(fund, tag)), admin, 201));
        String id = d.get("id").asText();
        String receipt = d.get("receiptNo").asText();
        String body = """
                {"contactId":"%s","fundId":"%s","amount":501,"paymentMode":"ZELLE","reference":"Z-1",
                 "donatedAt":"2026-03-12T17:00:00Z","notes":"corrected"}""".formatted(d.get("contactId").asText(), otherFund);

        call(json(put("/api/donations/" + id), body), treasurer, 403);              // administrators only

        JsonNode fixed = read(call(json(put("/api/donations/" + id), body), admin, 200));
        assertThat(fixed.get("receiptNo").asText()).isEqualTo(receipt);
        assertThat(fixed.get("amount").decimalValue()).isEqualByComparingTo("501");
        assertThat(fixed.get("paymentMode").asText()).isEqualTo("ZELLE");
        assertThat(fixed.get("fundId").asText()).isEqualTo(otherFund);
        assertThat(fixed.get("donatedAt").asText()).startsWith("2026-03-12");

        // no date: the date stays as it was
        JsonNode same = read(call(json(put("/api/donations/" + id), body.replace("\"donatedAt\":\"2026-03-12T17:00:00Z\",", "")), admin, 200));
        assertThat(same.get("donatedAt").asText()).startsWith("2026-03-12");

        // the receipt's fiscal year can't change
        JsonNode refused = read(call(json(put("/api/donations/" + id), body.replace("2026-03-12", "2025-12-30")), admin, 400));
        assertThat(refused.get("detail").asText()).contains("void it and record it again");

        // a voided donation can't be changed
        call(json(post("/api/donations/" + id + "/void"), "{\"reason\":\"test\"}"), admin, 200);
        call(json(put("/api/donations/" + id), body), admin, 400);
    }

    @Test
    void donationsAreFoundByDonorReceiptReferenceOrAmount() throws Exception {
        String fund = read(call(get("/api/funds"), admin, 200)).get(0).get("id").asText();
        String tag = UUID.randomUUID().toString().substring(0, 8);
        JsonNode d = read(call(json(post("/api/donations"), """
                {"fundId":"%s","amount":1234.56,"paymentMode":"ZELLE","reference":"REF-%s",
                 "donorFirstName":"Search","donorLastName":"Find%s","donorEmail":"find-%s@test.local"}"""
                .formatted(fund, tag, tag, tag)), admin, 201));
        String receipt = d.get("receiptNo").asText();

        for (String q : List.of("search find" + tag, "FIND-" + tag + "@test", "ref-" + tag, receipt, "$1,234.56")) {
            JsonNode page = read(call(get("/api/donations").param("q", q), admin, 200));
            assertThat(page.toString()).as(q).contains(receipt);
        }
        JsonNode none = read(call(get("/api/donations").param("q", "no-such-donor-" + tag), admin, 200));
        assertThat(none.get("content").size()).isZero();
    }

    private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder req, String body) {
        return req.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private MockHttpServletResponse call(MockHttpServletRequestBuilder req, String token, int expected) throws Exception {
        var res = mvc.perform(req.with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn().getResponse();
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
