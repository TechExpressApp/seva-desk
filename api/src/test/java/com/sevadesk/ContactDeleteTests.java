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
                {"contactId":"%s","spentOn":"2026-12-01","amount":25,"purpose":"GROCERY","category":"PRASADAM"}""".formatted(id)), admin, 201);

        JsonNode links = read(call(get("/api/contacts/" + id + "/links"), admin, 200));
        assertThat(links.get("canDelete").asBoolean()).isFalse();
        assertThat(links.get("expenses").asInt()).isEqualTo(1);
        assertThat(links.get("reason").asText()).contains("1 expense").contains(last);

        JsonNode refused = read(call(delete("/api/contacts/" + id), admin, 409));
        assertThat(refused.get("detail").asText()).contains("can't be deleted");
        call(get("/api/contacts/" + id), admin, 200);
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
