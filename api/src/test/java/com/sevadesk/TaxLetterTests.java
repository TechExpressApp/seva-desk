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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Year-end donation letters: settings, the donors of a year, PDFs and email. */
class TaxLetterTests extends PostgresTestBase {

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
            for (var u : List.of(new String[]{"taxletter-admin@test.local", "ADMIN"},
                    new String[]{"taxletter-treasurer@test.local", "TREASURER"})) {
                if (users.findByEmailIgnoreCase(u[0]).isEmpty()) {
                    users.save(new AppUser(u[0], encoder.encode("test-password-1"), "Tester", List.of(u[1])));
                }
            }
        });
        admin = login("taxletter-admin@test.local");
        treasurer = login("taxletter-treasurer@test.local");
    }

    @Test
    void lettersNeedSettingsThenListEachDonationOfTheYear() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String fund = read(call(get("/api/funds"), admin, 200)).get(0).get("id").asText();
        JsonNode d = read(call(json(post("/api/donations"), """
                {"fundId":"%s","amount":1001,"paymentMode":"CHEQUE","reference":"CHK-1","donatedAt":"2025-06-15T16:00:00Z",
                 "donorFirstName":"Letter","donorLastName":"Donor%s","donorEmail":"letter-%s@test.local"}"""
                .formatted(fund, tag, tag)), admin, 201));
        String contact = d.get("contactId").asText();
        call(json(post("/api/donations"), """
                {"contactId":"%s","fundId":"%s","amount":50,"paymentMode":"IN_KIND","notes":"Rice bags","donatedAt":"2025-08-01T16:00:00Z"}"""
                .formatted(contact, fund)), admin, 201);
        call(json(post("/api/donations"), """
                {"contactId":"%s","fundId":"%s","amount":7,"paymentMode":"CASH","donatedAt":"2024-08-01T16:00:00Z"}"""
                .formatted(contact, fund)), admin, 201);                      // another year: not on the 2025 letter

        JsonNode year = read(call(get("/api/tax-letters/2025"), admin, 200));
        JsonNode me = null;
        for (JsonNode row : year.get("donors")) if (row.get("contactId").asText().equals(contact)) me = row;
        assertThat(me).isNotNull();
        assertThat(me.get("gifts").asInt()).isEqualTo(2);
        assertThat(me.get("total").decimalValue()).isEqualByComparingTo("1001");   // in-kind has no value

        // settings first: the EIN, signer and signature are required
        call(get("/api/tax-letters/2025/" + contact + "/pdf"), admin, 409);
        String settings = """
                {"legalName":"Test Temple Inc","ein":"12-3456789","address":"1 Temple Rd\\nSomerset, NJ 08873",
                 "signerName":"Test President","signerTitle":"President"}""";
        call(json(put("/api/tax-letters/settings"), settings), treasurer, 403);      // administrators only
        call(json(put("/api/tax-letters/settings"), settings), admin, 200);
        call(multipart("/api/tax-letters/settings/signature").file(new MockMultipartFile("file", "s.png", "image/png", png()))
                .with(r -> { r.setMethod("PUT"); return r; }), admin, 204);
        assertThat(read(call(get("/api/tax-letters/settings"), admin, 200)).get("missing").size()).isZero();

        var res = call(get("/api/tax-letters/2025/" + contact + "/pdf"), treasurer, 200);
        assertThat(res.getContentType()).isEqualTo("application/pdf");
        String text = pdfText(res.getContentAsByteArray());
        assertThat(text).contains("Letter Donor" + tag).contains("12-3456789").contains("$1,001.00").doesNotContain("ISK/2025")
                .contains("Rice bags").contains("No goods or services were provided").contains("Test President")
                .doesNotContain("$7.00");

        assertThat(pdfText(call(get("/api/tax-letters/2025/pdf"), admin, 200).getContentAsByteArray()))
                .contains("Letter Donor" + tag);

        // email isn't set up in tests: the send is refused and nothing is recorded as sent
        call(post("/api/tax-letters/2025/" + contact + "/email"), admin, 502);
        JsonNode again = read(call(get("/api/tax-letters/2025"), admin, 200));
        for (JsonNode row : again.get("donors")) {
            if (row.get("contactId").asText().equals(contact)) assertThat(row.get("emailedAt").isNull()).isTrue();
        }
    }

    private static byte[] png() throws Exception {
        var img = new java.awt.image.BufferedImage(120, 40, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static String pdfText(byte[] pdf) throws Exception {
        try (var doc = org.apache.pdfbox.Loader.loadPDF(pdf)) {
            return new org.apache.pdfbox.text.PDFTextStripper().getText(doc);
        }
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
