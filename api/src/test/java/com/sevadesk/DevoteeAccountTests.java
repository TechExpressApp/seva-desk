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
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * App accounts: anyone signs up with email and password, confirms the email, then sees only their own donations,
 * registrations and profile. Staff (any role) also keep the admin; devotees can't reach any admin data.
 */
class DevoteeAccountTests extends PostgresTestBase {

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
        clearInvocations(mailer);
        when(mailer.enabled()).thenReturn(true);
        when(mailer.send(anyString(), anyString(), anyString())).thenReturn(true);
        TenantContext.runAs(somerset(), () -> {
            if (users.findByEmailIgnoreCase("app-admin@test.local").isEmpty()) {
                users.save(new AppUser("app-admin@test.local", encoder.encode("admin-password-1"), "Admin", List.of("ADMIN")));
            }
        });
        admin = login("app-admin@test.local", "admin-password-1", 200);
    }

    @Test
    void signUpConfirmTheEmailThenSignIn() throws Exception {
        String email = unique("devotee");
        call(post("/api/auth/signup"), null, signUp("Madhava", "Rao", email, "short"), 400);
        call(post("/api/auth/signup"), null, signUp("Madhava", "Rao", email, "gita-108!"), 202);

        // no sign-in until the email is confirmed; the right password sends a fresh link
        call(post("/api/auth/login"), null, "{\"email\":\"%s\",\"password\":\"gita-108!\"}".formatted(email), 403);
        String link = lastLink(email, "/app/verify-email");
        call(post("/api/auth/verify-email"), null, "{\"token\":\"bad\"}", 400);

        var res = mvc.perform(post("/api/auth/verify-email").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"%s\",\"password\":\"gita-108!\"}".formatted(link))).andReturn().getResponse();
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(200);
        JsonNode me = json.readTree(res.getContentAsString());
        assertThat(me.get("staff").asBoolean()).isFalse();
        assertThat(me.get("modules").size()).isZero();
        assertThat(me.get("displayName").asText()).isEqualTo("Madhava Rao");

        String token = login(email, "gita-108!", 200);
        assertThat(call(get("/api/auth/me"), token, null, 200).get("staff").asBoolean()).isFalse();
        // the link works once
        call(post("/api/auth/verify-email"), null, "{\"token\":\"%s\"}".formatted(link), 400);
    }

    @Test
    void devoteesCantReachAnyAdminData() throws Exception {
        String token = readyDevotee(unique("curious"));
        for (String path : List.of("/api/contacts", "/api/donations", "/api/donors", "/api/events", "/api/users",
                "/api/event-registrations", "/api/expenses", "/api/shop/orders", "/api/dashboard/summary")) {
            var res = mvc.perform(get(path).with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .andReturn().getResponse();
            assertThat(res.getStatus()).as(path).isIn(403, 404);
        }
        // and the staff list doesn't include app accounts
        assertThat(call(get("/api/users"), admin, null, 200).toString()).doesNotContain("curious-");
    }

    @Test
    void myProfileIsMyContactRecord() throws Exception {
        String email = unique("giver");
        String token = readyDevotee(email);
        String fund = call(get("/api/funds"), admin, null, 200).get(0).get("id").asText();
        // a gift recorded by the front desk under my email makes the contact record
        call(post("/api/donations"), admin, """
                {"fundId":"%s","amount":108,"paymentMode":"CASH","donorFirstName":"Giver","donorLastName":"Mine","donorEmail":"%s"}"""
                .formatted(fund, email), 201);

        // the app has no giving history page any more
        var gone = mvc.perform(get("/api/me/donations").with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn().getResponse();
        assertThat(gone.getStatus()).isIn(404, 405);

        // the profile is my contact record; saving it updates that record
        JsonNode profile = call(get("/api/me/profile"), token, null, 200);
        assertThat(profile.get("firstName").asText()).isEqualTo("Giver");
        call(put("/api/me/profile"), token, """
                {"firstName":"Giver","lastName":"Mine","phone":"+1 732 555 0108","city":"Edison","state":"NJ",
                 "okToEmail":true,"okToWhatsapp":false}""", 200);
        assertThat(call(get("/api/me/profile"), token, null, 200).get("city").asText()).isEqualTo("Edison");
    }

    @Test
    void registerForAnEventOnce() throws Exception {
        String email = unique("pilgrim");
        String token = readyDevotee(email);
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String starts = Instant.now().plus(10, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS).toString();
        String eventId = call(post("/api/events"), admin,
                "{\"title\":\"App Fest " + tag + "\",\"startsAt\":\"" + starts + "\",\"status\":\"PUBLISHED\"}", 201).get("id").asText();

        JsonNode upcoming = call(get("/api/me/events"), token, null, 200);
        assertThat(upcoming.toString()).contains("App Fest " + tag);
        String body = "{\"phone\":\"732 555 0199\",\"city\":\"Somerset\",\"state\":\"NJ\",\"age\":30}";
        call(post("/api/me/events/" + eventId + "/register"), token, body, 201);
        call(post("/api/me/events/" + eventId + "/register"), token, body, 409);
        assertThat(call(get("/api/me/registrations"), token, null, 200).toString()).contains("App Fest " + tag);
        // the front desk sees it under Registrations
        assertThat(call(get("/api/event-registrations"), admin, null, 200).toString()).contains(email);
    }

    @Test
    void signingUpWithAnExistingEmailChangesNothingAndRevealsNothing() throws Exception {
        // the admin's address: same answer as for a new one, the password stays, and a reset link is emailed instead
        call(post("/api/auth/signup"), null, signUp("Someone", "Else", "app-admin@test.local", "takeover-123"), 202);
        login("app-admin@test.local", "takeover-123", 401);
        login("app-admin@test.local", "admin-password-1", 200);
        verify(mailer).send(eq("app-admin@test.local"), anyString(), contains("/app/reset-password?token="));
    }

    @Test
    void devoteesCanDeleteTheirAccountStaffCant() throws Exception {
        String email = unique("leaver");
        String token = readyDevotee(email);
        call(post("/api/auth/delete-account"), token, "{\"password\":\"wrong-password\"}", 400);
        call(post("/api/auth/delete-account"), token, "{\"password\":\"gita-108!\"}", 204);
        login(email, "gita-108!", 401);
        call(post("/api/auth/delete-account"), admin, "{\"password\":\"admin-password-1\"}", 400);
    }

    @Test
    void anAdminCanMakeAnAppUserStaff() throws Exception {
        String email = unique("helper");
        String token = readyDevotee(email);
        JsonNode created = call(post("/api/users"), admin, """
                {"displayName":"Helper","email":"%s","roles":["FRONT_DESK"]}""".formatted(email), 201);
        assertThat(created.get("existingAppLogin").asBoolean()).isTrue();
        // roles changed, so the old sign-in ends; the same password now opens the admin too
        call(get("/api/auth/me"), token, null, 401);
        JsonNode me = call(get("/api/auth/me"), login(email, "gita-108!", 200), null, 200);
        assertThat(me.get("staff").asBoolean()).isTrue();
        assertThat(me.get("modules").toString()).contains("contacts", "registrations", "guesthouse").doesNotContain("donations", "donors");
        assertThat(call(get("/api/users"), admin, null, 200).toString()).contains(email);
    }

    @Test
    void thePhoneAppsGetTheirTokenDirectlyAndOnlyTheyMayCallFromAnotherOrigin() throws Exception {
        String email = unique("phone");
        readyDevotee(email);
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).header("X-SevaDesk-App", "1")
                .header("Origin", "capacitor://localhost").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"gita-108!\"}".formatted(email))).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getHeader(HttpHeaders.SET_COOKIE)).as("no cookie for the app").isNull();
        assertThat(res.getHeader("Access-Control-Expose-Headers")).contains("X-Auth-Token");
        String token = res.getHeader("X-Auth-Token");
        assertThat(token).isNotBlank();
        // a long-lived sign-in (60 days), unlike the website's 8 hours
        var claims = json.readTree(java.util.Base64.getUrlDecoder().decode(token.split("\\.")[1]));
        assertThat(claims.get("exp").asLong() - claims.get("iat").asLong()).isEqualTo(60L * 24 * 3600);
        assertThat(call(get("/api/me/profile"), token, null, 200).get("email").asText()).isNotBlank();

        // the browser preflight: the apps are allowed, other websites are not
        var ok = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options("/api/me/profile")
                .with(host(SITE)).header("Origin", "https://localhost").header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "authorization")).andReturn().getResponse();
        assertThat(ok.getStatus()).isEqualTo(200);
        assertThat(ok.getHeader("Access-Control-Allow-Origin")).isEqualTo("https://localhost");
        assertThat(ok.getHeader("Access-Control-Allow-Credentials")).isNull();
        var evil = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options("/api/me/profile")
                .with(host(SITE)).header("Origin", "https://evil.example").header("Access-Control-Request-Method", "GET"))
                .andReturn().getResponse();
        assertThat(evil.getHeader("Access-Control-Allow-Origin")).as("other websites get no permission").isNull();
        // and the temple's own website keeps working, whatever the scheme the proxy reports
        mvc.perform(get("/api/auth/me").with(host(SITE)).header("Origin", "https://" + SITE)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
    }

    // ---- helpers ----

    @Test
    void someoneWhoSignsUpFirstWithAnotherPersonsEmailCantTakeTheAccount() throws Exception {
        String email = unique("victim");
        // the attacker signs up first with the victim's email and their own password
        call(post("/api/auth/signup"), null, signUp("Not", "Them", email, "attacker-pw-1"), 202);
        // the real owner signs up later with their own password: theirs replaces the attacker's
        call(post("/api/auth/signup"), null, signUp("Real", "Owner", email, "owner-pw-108"), 202);
        String link = lastLink(email, "/app/verify-email");

        // the link alone isn't enough, and the attacker's password doesn't work with it
        call(post("/api/auth/verify-email"), null, "{\"token\":\"%s\"}".formatted(link), 400);
        JsonNode wrong = call(post("/api/auth/verify-email"), null,
                "{\"token\":\"%s\",\"password\":\"attacker-pw-1\"}".formatted(link), 400);
        assertThat(wrong.get("detail").asText()).contains("isn't the password you chose");
        // the owner confirms with their password (the link still works after a wrong try)
        call(post("/api/auth/verify-email"), null, "{\"token\":\"%s\",\"password\":\"owner-pw-108\"}".formatted(link), 200);
        login(email, "attacker-pw-1", 401);
        login(email, "owner-pw-108", 200);
    }

    @Test
    void addingStaffWithAnUnconfirmedAppLoginReplacesItsPassword() throws Exception {
        String email = unique("newstaff");
        call(post("/api/auth/signup"), null, signUp("Pre", "Registered", email, "attacker-pw-2"), 202);   // never confirmed
        JsonNode added = call(post("/api/users"), admin, """
                {"displayName":"New Treasurer","email":"%s","roles":["TREASURER"]}""".formatted(email), 201);
        assertThat(added.get("emailSent").asBoolean()).isTrue();                 // an invite goes to the real address
        login(email, "attacker-pw-2", 401);                                       // the old password is gone
    }

    /** Signs up, confirms the email and signs in. @return the sign-in token */
    private String readyDevotee(String email) throws Exception {
        call(post("/api/auth/signup"), null, signUp("Giver", "Mine", email, "gita-108!"), 202);
        call(post("/api/auth/verify-email"), null, "{\"token\":\"%s\",\"password\":\"gita-108!\"}".formatted(lastLink(email, "/app/verify-email")), 200);
        return login(email, "gita-108!", 200);
    }

    private String lastLink(String email, String path) {
        var body = ArgumentCaptor.forClass(String.class);
        verify(mailer, atLeastOnce()).send(eq(email), anyString(), body.capture());
        var m = Pattern.compile(Pattern.quote(path) + "\\?token=([A-Za-z0-9_-]+)").matcher(body.getValue());
        assertThat(m.find()).as(body.getValue()).isTrue();
        return m.group(1);
    }

    private static String signUp(String first, String last, String email, String password) {
        return "{\"firstName\":\"%s\",\"lastName\":\"%s\",\"email\":\"%s\",\"password\":\"%s\"}".formatted(first, last, email, password);
    }

    private String unique(String who) {
        return who + "-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
    }

    private String login(String email, String password, int expected) throws Exception {
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password))).andReturn().getResponse();
        assertThat(res.getStatus()).as("login " + email + " " + res.getContentAsString()).isEqualTo(expected);
        if (expected != 200) return null;
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        return c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }

    private JsonNode call(MockHttpServletRequestBuilder req, String token, String body, int expectedStatus) throws Exception {
        req.with(host(SITE));
        if (token != null) req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (body != null) req.contentType(MediaType.APPLICATION_JSON).content(body);
        var res = mvc.perform(req).andReturn().getResponse();
        assertThat(res.getStatus()).as(req + " → " + res.getContentAsString()).isEqualTo(expectedStatus);
        String text = res.getContentAsString();
        return text.isBlank() ? json.nullNode() : json.readTree(text);
    }

    private TenantContext.TenantRef somerset() {
        return tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow().toRef();
    }
}
