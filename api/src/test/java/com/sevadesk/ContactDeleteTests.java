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

/** Administrators delete duplicate contacts, but never one linked to donations, expenses, orders or registrations. */
class ContactDeleteTests extends PostgresTestBase {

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
            for (var u : List.of(new String[]{"cdelete-admin@test.local", "ADMIN"},
                    new String[]{"cdelete-treasurer@test.local", "TREASURER"})) {
                if (users.findByEmailIgnoreCase(u[0]).isEmpty()) {
                    users.save(new AppUser(u[0], encoder.encode("test-password-1"), "Tester", List.of(u[1])));
                }
            }
        });
        admin = login("cdelete-admin@test.local");
        treasurer = login("cdelete-treasurer@test.local");
    }

    @Test
    void anUnlinkedDuplicateIsDeletedByAnAdminOnly() throws Exception {
        String id = newContact("Dup" + UUID.randomUUID().toString().substring(0, 8));

        JsonNode links = read(call(get("/api/contacts/" + id + "/links"), admin, 200));
        assertThat(links.get("canDelete").asBoolean()).isTrue();

        call(delete("/api/contacts/" + id), treasurer, 403);                 // administrators only
        call(delete("/api/contacts/" + id), admin, 204);
        call(get("/api/contacts/" + id), admin, 404);
    }

    @Test
    void aContactWithAnExpenseIsKept() throws Exception {
        String last = "Spender" + UUID.randomUUID().toString().substring(0, 8);
        String id = newContact(last);
        call(post("/api/expenses").contentType(MediaType.APPLICATION_JSON).content("""
                {"contactId":"%s","spentOn":"2026-12-01","amount":25,"category":"PRASADAM"}""".formatted(id)), admin, 201);

        JsonNode links = read(call(get("/api/contacts/" + id + "/links"), admin, 200));
        assertThat(links.get("canDelete").asBoolean()).isFalse();
        assertThat(links.get("expenses").asInt()).isEqualTo(1);
        assertThat(links.get("reason").asText()).contains("1 expense").contains(last);

        JsonNode refused = read(call(delete("/api/contacts/" + id), admin, 409));
        assertThat(refused.get("detail").asText()).contains("can't be deleted");
        call(get("/api/contacts/" + id), admin, 200);
    }

    @Test
    void aDuplicateIsMergedIntoTheKeptContact() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String fund = read(call(get("/api/funds"), admin, 200)).get(0).get("id").asText();
        // the kept record has an email; the duplicate (a slightly different name) has a phone and two donations
        String keep = read(call(post("/api/contacts").contentType(MediaType.APPLICATION_JSON).content("""
                {"firstName":"Merge","lastName":"Keep%s","email":"keep-%s@test.local","consentEmail":true,"consentWhatsapp":true}"""
                .formatted(tag, tag)), admin, 201)).get("id").asText();
        String dup = read(call(post("/api/contacts").contentType(MediaType.APPLICATION_JSON).content("""
                {"firstName":"Merg","lastName":"Keep%s","phone":"+1 732 555 0199","city":"Edison","consentEmail":true,"consentWhatsapp":false}"""
                .formatted(tag)), admin, 201)).get("id").asText();
        for (int amount : new int[]{11, 21}) {
            call(post("/api/donations").contentType(MediaType.APPLICATION_JSON).content("""
                    {"contactId":"%s","fundId":"%s","amount":%d,"paymentMode":"CASH"}""".formatted(dup, fund, amount)), admin, 201);
        }
        call(post("/api/expenses").contentType(MediaType.APPLICATION_JSON).content("""
                {"contactId":"%s","spentOn":"2026-12-01","amount":5,"category":"PRASADAM"}""".formatted(dup)), admin, 201);

        String body = "{\"otherId\":\"%s\"}".formatted(dup);
        call(post("/api/contacts/" + keep + "/merge").contentType(MediaType.APPLICATION_JSON).content(body), treasurer, 403);
        call(post("/api/contacts/" + keep + "/merge").contentType(MediaType.APPLICATION_JSON)
                .content("{\"otherId\":\"%s\"}".formatted(keep)), admin, 400);

        JsonNode merged = read(call(post("/api/contacts/" + keep + "/merge").contentType(MediaType.APPLICATION_JSON)
                .content(body), admin, 200));
        assertThat(merged.get("donations").asInt()).isEqualTo(2);
        assertThat(merged.get("expenses").asInt()).isEqualTo(1);
        JsonNode c = merged.get("contact");
        assertThat(c.get("firstName").asText()).isEqualTo("Merge");               // the kept record's name wins
        assertThat(c.get("email").asText()).isEqualTo("keep-" + tag + "@test.local");
        assertThat(c.get("phone").asText()).isEqualTo("+1 732 555 0199");          // blanks filled from the duplicate
        assertThat(c.get("city").asText()).isEqualTo("Edison");
        assertThat(c.get("consentWhatsapp").asBoolean()).isFalse();               // an opt-out is kept

        call(get("/api/contacts/" + dup), admin, 404);
        JsonNode links = read(call(get("/api/contacts/" + keep + "/links"), admin, 200));
        assertThat(links.get("donations").asInt()).isEqualTo(2);
        assertThat(links.get("expenses").asInt()).isEqualTo(1);
    }

    @Test
    void contactsAreFoundByFullName() throws Exception {
        String last = "Fullname" + UUID.randomUUID().toString().substring(0, 8);
        String id = newContact(last);
        // newContact uses the first name "Test"; extra spaces and any case still find it
        JsonNode page = read(call(get("/api/contacts").param("q", "  test   " + last.toUpperCase() + " "), admin, 200));
        assertThat(page.get("content").toString()).contains(id);
    }

    @Test
    void theAddressIsSavedWithoutLosingOtherDetails() throws Exception {
        String id = read(call(post("/api/contacts").contentType(MediaType.APPLICATION_JSON).content("""
                {"firstName":"Addr","lastName":"Test","city":"Somerset","consentEmail":true,"consentWhatsapp":true,
                 "customFields":{"source":"website"},
                 "address":{"addressLine1":" 1 Temple Rd ","addressLine2":"Apt 2","state":"NJ","zip":"08873","country":"USA"}}"""),
                admin, 201)).get("id").asText();
        var f = read(call(get("/api/contacts/" + id), admin, 200)).get("customFields");
        assertThat(f.get("addressLine1").asText()).isEqualTo("1 Temple Rd");
        assertThat(f.get("country").asText()).isEqualTo("USA");
        assertThat(f.get("source").asText()).isEqualTo("website");

        // the admin form clears line 2 and changes the country; other details stay
        call(put("/api/contacts/" + id).contentType(MediaType.APPLICATION_JSON).content("""
                {"firstName":"Addr","lastName":"Test","city":"Somerset","consentEmail":true,"consentWhatsapp":true,
                 "address":{"addressLine1":"1 Temple Rd","addressLine2":"","state":"NJ","zip":"08873","country":"India"}}"""),
                admin, 200);
        f = read(call(get("/api/contacts/" + id), admin, 200)).get("customFields");
        assertThat(f.has("addressLine2")).isFalse();
        assertThat(f.get("country").asText()).isEqualTo("India");
        assertThat(f.get("source").asText()).isEqualTo("website");
    }

    private String newContact(String lastName) throws Exception {
        var res = call(post("/api/contacts").contentType(MediaType.APPLICATION_JSON).content("""
                {"firstName":"Test","lastName":"%s","consentEmail":false,"consentWhatsapp":false}""".formatted(lastName)),
                admin, 201);
        return read(res).get("id").asText();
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
