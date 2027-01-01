package com.sevadesk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sevadesk.platform.AppUser;
import com.sevadesk.platform.AppUserRepository;
import com.sevadesk.platform.Mailer;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.Year;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Life members: reached at $3,333 of total giving, kept once given, welcomed once; staff can add and remove. */
class LifeMemberTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;
    @MockitoBean Mailer mailer;

    String admin;

    @BeforeEach
    void setUp() throws Exception {
        when(mailer.enabled()).thenReturn(true);
        when(mailer.send(anyString(), anyString(), anyString(), any())).thenReturn(true);
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        TenantContext.runAs(t.toRef(), () -> {
            if (users.findByEmailIgnoreCase("members-admin@test.local").isEmpty()) {
                users.save(new AppUser("members-admin@test.local", encoder.encode("test-password-1"), "Tester", List.of("ADMIN")));
            }
        });
        admin = login("members-admin@test.local");
    }

    @Test
    void reachingTheTotalMakesALifeMemberOnceAndForAll() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String email = "life-" + tag + "@test.local";
        String fund = read(call(get("/api/funds"), admin, 200)).get(0).get("id").asText();
        JsonNode first = read(call(json(post("/api/donations"), """
                {"fundId":"%s","amount":3000,"paymentMode":"CHEQUE","donatedAt":"%d-02-01T16:00:00Z",
                 "donorFirstName":"Life","donorLastName":"Giver%s","donorEmail":"%s"}"""
                .formatted(fund, templeToday().getYear() - 1, tag, email)), admin, 201));
        String contact = first.get("contactId").asText();
        assertThat(member(contact, false)).isNull();

        String second = read(call(json(post("/api/donations"), """
                {"contactId":"%s","fundId":"%s","amount":333,"paymentMode":"CASH","donatedAt":"%d-03-05T16:00:00Z"}"""
                .formatted(contact, fund, templeToday().getYear() - 1)), admin, 201)).get("id").asText();
        JsonNode m = member(contact, false);
        assertThat(m).isNotNull();
        assertThat(m.get("memberSince").asText()).isEqualTo((templeToday().getYear() - 1) + "-03-05");
        assertThat(m.get("source").asText()).isEqualTo("AUTO");
        assertThat(m.get("welcome").asText()).isEqualTo("SENT");
        verify(mailer, times(1)).send(eq(email), eq("Welcome, ISKCON Life Member"), contains("totalling $3,333 or more"), eq(copyTo()));
        assertThat(read(call(get("/api/donors/" + contact), admin, 200)).get("lifeMember").asBoolean()).isTrue();

        // voiding a gift doesn't take membership away, and nobody is welcomed twice
        call(json(post("/api/donations/" + second + "/void"), "{\"reason\":\"test\"}"), admin, 200);
        call(json(post("/api/donations"), """
                {"contactId":"%s","fundId":"%s","amount":1,"paymentMode":"CASH"}""".formatted(contact, fund)), admin, 201);
        assertThat(member(contact, false)).isNotNull();
        verify(mailer, times(1)).send(eq(email), anyString(), anyString(), any());

        // an ID like IS/<year>/<number>, and life membership can't be removed
        String id = m.get("memberId").asText();
        assertThat(id).matches("IS/" + (templeToday().getYear() - 1) + "/\\d{4,}");
        assertThat(mvc.perform(delete("/api/life-members/" + contact).with(host(SITE))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)).andReturn().getResponse().getStatus()).isIn(404, 405);
        assertThat(member(contact, false)).isNotNull();

        // an administrator can correct the ID (e.g. to match an existing card), but not to one already in use
        String card = "IS/2019/" + (100000 + Math.abs(tag.hashCode() % 800000));
        call(json(put("/api/life-members/" + contact + "/member-id"), "{\"memberId\":\"" + card.toLowerCase() + "\"}"), admin, 204);
        assertThat(member(contact, false).get("memberId").asText()).isEqualTo(card);
        call(json(put("/api/life-members/" + contact + "/member-id"), "{\"memberId\":\"1022\"}"), admin, 400);
        call(json(post("/api/life-members"), "{\"contactId\":\"%s\"}".formatted(contact)), admin, 400);
    }

    @Test
    void earlierTotalsCountAndNoEmailWithoutConsent() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        int year = templeToday().getYear() - 3;
        String csv = "Year,Amount,Name,Email\n%d,2000,Old Giver%s,old-%s@test.local\n%d,1333,Old Giver%s,old-%s@test.local\n"
                .formatted(year - 1, tag, tag, year, tag, tag);
        call(multipart("/api/donor-history/import").file(new MockMultipartFile("file", "e.csv", "text/csv",
                csv.getBytes(StandardCharsets.UTF_8))).param("save", "true"), admin, 200);
        JsonNode m = null;
        for (JsonNode x : read(call(get("/api/life-members").param("q", "giver" + tag), admin, 200)).get("members")) m = x;
        assertThat(m).isNotNull();
        assertThat(m.get("memberSince").asText()).isEqualTo(year + "-12-31");

        // a contact without email consent (added by hand) is marked, not emailed
        String quiet = read(call(json(post("/api/contacts"), """
                {"firstName":"Quiet","lastName":"Member%s","email":"quiet-%s@test.local","consentEmail":false,"consentWhatsapp":false}"""
                .formatted(tag, tag)), admin, 201)).get("id").asText();
        call(json(post("/api/life-members"), "{\"contactId\":\"%s\",\"note\":\"Paid at the desk\"}".formatted(quiet)), admin, 201);
        JsonNode q = member(quiet, false);
        assertThat(q.get("source").asText()).isEqualTo("MANUAL");
        assertThat(q.get("welcome").asText()).isEqualTo("NOT_SENT");
        verify(mailer, never()).send(eq("quiet-" + tag + "@test.local"), anyString(), anyString(), any());

        // added by hand with email consent: welcomed, with no amount mentioned (they may not have given it)
        String byHand = read(call(json(post("/api/contacts"), """
                {"firstName":"Hand","lastName":"Member%s","email":"hand-%s@test.local","consentEmail":true}"""
                .formatted(tag, tag)), admin, 201)).get("id").asText();
        call(json(post("/api/life-members"), "{\"contactId\":\"%s\"}".formatted(byHand)), admin, 201);
        var text = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(mailer).send(eq("hand-" + tag + "@test.local"), eq("Welcome, ISKCON Life Member"), text.capture(), eq(copyTo()));
        assertThat(text.getValue()).contains("Hare Krishna Hand").contains("welcome you as an ISKCON Life Member")
                .doesNotContain("$").doesNotContain("totalling")
                .containsPattern("Your life member ID is IS/\\d{4}/\\d{4,}\\.")
                .contains("passport-size photo").contains(copyTo() == null ? "reply to this email" : copyTo());
    }

    private JsonNode member(String contactId, boolean removed) throws Exception {
        for (JsonNode m : read(call(get("/api/life-members").param("removed", String.valueOf(removed)), admin, 200)).get("members")) {
            if (m.get("contactId").asText().equals(contactId)) return m;
        }
        return null;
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

    /** The temple's notification email, which gets a hidden copy of each welcome. */
    private String copyTo() {
        return tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow().getNotificationEmail();
    }
}
