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
import java.time.Year;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Giving from earlier years: totals loaded from a CSV, and archiving a finished year. */
class DonorHistoryTests extends PostgresTestBase {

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
            for (var u : List.of(new String[]{"history-admin@test.local", "ADMIN"},
                    new String[]{"history-treasurer@test.local", "TREASURER"})) {
                if (users.findByEmailIgnoreCase(u[0]).isEmpty()) {
                    users.save(new AppUser(u[0], encoder.encode("test-password-1"), "Tester", List.of(u[1])));
                }
            }
        });
        admin = login("history-admin@test.local");
        treasurer = login("history-treasurer@test.local");
    }

    @Test
    void earlierTotalsAreLoadedMatchedAndCountedInTotalGiven() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        int last = templeToday().getYear() - 1;
        String fund = read(call(get("/api/funds"), admin, 200)).get(0).get("id").asText();
        String known = read(call(json(post("/api/donations"), """
                {"fundId":"%s","amount":21,"paymentMode":"CASH","donorFirstName":"Known","donorLastName":"Giver%s",
                 "donorEmail":"known-%s@test.local"}""".formatted(fund, tag, tag)), admin, 201)).get("contactId").asText();

        String csv = """
                Year,Amount,Name,Email,Phone,Number of gifts
                %d,"$1,000.00",,KNOWN-%s@test.local,,4
                %d,100,New Person%s,,,
                %d,50,New Person%s,,,
                %d,10,Too Soon,,,
                abc,10,Bad Year,,,
                """.formatted(last, tag, last - 1, tag, last - 1, tag, last + 1, tag);
        JsonNode preview = upload(csv, false, treasurer, 200);
        assertThat(preview.get("saved").asBoolean()).isFalse();
        assertThat(preview.get("totals").asInt()).isEqualTo(2);
        assertThat(preview.get("amount").decimalValue()).isEqualByComparingTo("1150");
        assertThat(preview.get("newContacts").asInt()).isEqualTo(1);
        assertThat(preview.get("skipped").asInt()).isEqualTo(2);
        assertThat(donor(known).get("earlier").decimalValue()).isEqualByComparingTo("0");   // a preview saves nothing

        upload(csv, true, treasurer, 200);
        JsonNode k = donor(known);
        assertThat(k.get("earlier").decimalValue()).isEqualByComparingTo("1000");
        assertThat(k.get("total").decimalValue()).isEqualByComparingTo("1021");
        assertThat(k.get("gifts").asInt()).isEqualTo(5);

        // the Donors page: the new donor (only earlier giving) is listed, with both rows of the year added up
        JsonNode page = read(call(get("/api/donors").param("q", "person" + tag), admin, 200));
        assertThat(page.get("totalDonors").asInt()).isEqualTo(1);
        assertThat(page.at("/content/0/total").decimalValue()).isEqualByComparingTo("150");

        // uploading the same year again replaces the loaded total instead of adding to it
        JsonNode again = upload("Year,Amount,Email\n%d,700,known-%s@test.local\n".formatted(last, tag), true, treasurer, 200);
        assertThat(again.get("replaced").asInt()).isEqualTo(1);
        assertThat(donor(known).get("total").decimalValue()).isEqualByComparingTo("721");

        upload("Name,Amount\nX,1\n", false, treasurer, 400);                                // no Year column
        call(multipart("/api/donor-history/import").file(new MockMultipartFile("file", "t.csv", "text/csv", new byte[]{1})),
                login("history-admin@test.local"), 400);
    }

    @Test
    void archivingAYearKeepsTheTotalsSavesTheCsvAndRemovesTheDonations() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        int year = templeToday().getYear() - 20;                       // a year no other test uses
        String fund = read(call(get("/api/funds"), admin, 200)).get(0).get("id").asText();
        JsonNode first = read(call(json(post("/api/donations"), """
                {"fundId":"%s","amount":101,"paymentMode":"CHEQUE","reference":"CHK-%s","donatedAt":"%d-03-01T16:00:00Z",
                 "donorFirstName":"Archive","donorLastName":"Donor%s","donorEmail":"archive-%s@test.local"}"""
                .formatted(fund, tag, year, tag, tag)), admin, 201));
        String contact = first.get("contactId").asText();
        String receipt = first.get("receiptNo").asText();
        call(json(post("/api/donations"), """
                {"contactId":"%s","fundId":"%s","amount":50,"paymentMode":"CASH","donatedAt":"%d-07-01T16:00:00Z"}"""
                .formatted(contact, fund, year)), admin, 201);
        String voided = read(call(json(post("/api/donations"), """
                {"contactId":"%s","fundId":"%s","amount":9,"paymentMode":"CASH","donatedAt":"%d-08-01T16:00:00Z"}"""
                .formatted(contact, fund, year)), admin, 201)).get("id").asText();
        call(json(post("/api/donations/" + voided + "/void"), "{\"reason\":\"test\"}"), admin, 200);
        call(json(post("/api/donations"), """
                {"fundId":"%s","amount":5,"paymentMode":"CASH","donatedAt":"%d-09-01T16:00:00Z"}"""
                .formatted(fund, year)), admin, 201);                                       // anonymous

        call(get("/api/donor-history/archives/" + year + "/preview"), treasurer, 403);      // administrators only
        JsonNode p = read(call(get("/api/donor-history/archives/" + year + "/preview"), admin, 200));
        assertThat(p.get("donations").asInt()).isEqualTo(3);
        assertThat(p.get("voided").asInt()).isEqualTo(1);
        assertThat(p.get("total").decimalValue()).isEqualByComparingTo("156");
        assertThat(p.get("anonymousTotal").decimalValue()).isEqualByComparingTo("5");
        call(get("/api/donor-history/archives/" + templeToday().getYear() + "/preview"), admin, 400);   // not over yet

        call(post("/api/donor-history/archives/" + year).param("confirm", String.valueOf(year - 1)), admin, 400);
        JsonNode a = read(call(post("/api/donor-history/archives/" + year).param("confirm", String.valueOf(year)), admin, 200));
        assertThat(a.get("fileOnServer").asBoolean()).isTrue();
        assertThat(a.get("total").decimalValue()).isEqualByComparingTo("156");

        // the donations are gone, the donor keeps their total, and the CSV has every donation (voided too)
        assertThat(read(call(get("/api/donations").param("q", receipt), admin, 200)).get("content").size()).isZero();
        JsonNode d = donor(contact);
        assertThat(d.get("total").decimalValue()).isEqualByComparingTo("151");
        assertThat(d.get("earlier").decimalValue()).isEqualByComparingTo("151");
        assertThat(d.get("gifts").asInt()).isEqualTo(2);
        String file = call(get("/api/donor-history/archives/" + year + "/csv"), treasurer, 200).getContentAsString(StandardCharsets.UTF_8);
        assertThat(file).contains("Receipt no", receipt, "CHK-" + tag, "archive-" + tag + "@test.local", "VOIDED", "Anonymous");
        assertThat(file.lines().count()).isEqualTo(5);

        // the year is closed
        call(post("/api/donor-history/archives/" + year).param("confirm", String.valueOf(year)), admin, 400);
        call(json(post("/api/donations"), """
                {"contactId":"%s","fundId":"%s","amount":1,"paymentMode":"CASH","donatedAt":"%d-10-01T16:00:00Z"}"""
                .formatted(contact, fund, year)), admin, 400);
        call(get("/api/tax-letters/" + Math.max(year, 2000)), admin, year >= 2000 ? 409 : 400);
        assertThat(read(call(get("/api/donor-history/years"), admin, 200)).toString()).contains("\"year\":" + year);
    }

    private JsonNode donor(String contactId) throws Exception {
        return read(call(get("/api/donors/" + contactId), admin, 200));
    }

    private JsonNode upload(String csv, boolean save, String token, int expected) throws Exception {
        var file = new MockMultipartFile("file", "earlier.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        return read(call(multipart("/api/donor-history/import").file(file).param("save", String.valueOf(save)), token, expected));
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
