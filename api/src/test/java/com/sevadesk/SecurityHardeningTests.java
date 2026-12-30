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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Guards against attacks: wrong-password lockout, cleaned event descriptions, the website's Content-Security-Policy. */
class SecurityHardeningTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;

    @BeforeEach
    void setUp() {
        TenantContext.runAs(tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow().toRef(), () -> {
            if (users.findByEmailIgnoreCase("guard-admin@test.local").isEmpty()) {
                users.save(new AppUser("guard-admin@test.local", encoder.encode("admin-password-1"), "Admin", List.of("ADMIN")));
            }
        });
    }

    @Test
    void fiveWrongPasswordsLockTheAccountForAWhile() throws Exception {
        String email = "locked-" + UUID.randomUUID().toString().substring(0, 8) + "@test.local";
        TenantContext.runAs(tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow().toRef(), () ->
                users.save(new AppUser(email, encoder.encode("right-password-1"), "Treasurer", List.of("TREASURER"))));
        for (int i = 0; i < 5; i++) assertThat(login(email, "guess-" + i)).isEqualTo(401);
        // now even the right password is refused until the 15 minutes are up
        assertThat(login(email, "right-password-1")).isEqualTo(429);
        assertThat(login(email.toUpperCase(), "right-password-1")).isEqualTo(429);   // same account, any case

        // another account is not affected, and an unknown email is just a wrong login
        assertThat(login("guard-admin@test.local", "admin-password-1")).isEqualTo(200);
        assertThat(login("nobody-" + UUID.randomUUID() + "@test.local", "whatever")).isEqualTo(401);
    }

    @Test
    void eventDescriptionsLoseScriptsAndThePageHasAContentSecurityPolicy() throws Exception {
        String admin = token("guard-admin@test.local", "admin-password-1");
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String starts = Instant.now().plus(12, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS).toString();
        String description = "<p>Join us for <b>kirtan</b> <a href=\\\"/events\\\">more</a></p>"
                + "<script>alert(1)</script><img src=\\\"x\\\" onerror=\\\"alert(2)\\\">"
                + "<a href=\\\"javascript:alert(3)\\\">click</a>";
        var res = mvc.perform(post("/api/events").with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Guarded Fest " + tag + "\",\"startsAt\":\"" + starts + "\",\"status\":\"PUBLISHED\","
                        + "\"description\":\"" + description + "\"}")).andReturn().getResponse();
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(201);
        JsonNode event = json.readTree(res.getContentAsString());
        String saved = event.get("description").asText();
        assertThat(saved).contains("<b>kirtan</b>").contains("href=\"/events\"")
                .doesNotContain("<script").doesNotContain("onerror").doesNotContain("javascript:");

        var page = mvc.perform(get("/events/" + event.get("slug").asText()).with(host(SITE))).andReturn().getResponse();
        assertThat(page.getStatus()).isEqualTo(200);
        String html = page.getContentAsString();
        assertThat(html).contains("<b>kirtan</b>").doesNotContain("alert(");
        String csp = page.getHeader("Content-Security-Policy");
        assertThat(csp).contains("script-src 'self' 'nonce-").contains("object-src 'none'")
                .contains("form-action 'self' https://checkout.stripe.com");
    }

    @Test
    void inlineScriptsCarryThisRequestsNonce() throws Exception {
        var page = mvc.perform(get("/donate").with(host(SITE))).andReturn().getResponse();
        var m = Pattern.compile("'nonce-([^']+)'").matcher(page.getHeader("Content-Security-Policy"));
        assertThat(m.find()).isTrue();
        String html = page.getContentAsString();
        assertThat(html).contains("<script nonce=\"" + m.group(1) + "\">");
        assertThat(Pattern.compile("<script(?![^>]*(src=|nonce=|ld\\+json))").matcher(html).find())
                .as("every inline script has the nonce").isFalse();
        assertThat(html).doesNotContain(" onchange=").doesNotContain(" onclick=");

        // the second visit gets a different nonce
        var again = mvc.perform(get("/donate").with(host(SITE))).andReturn().getResponse();
        assertThat(again.getHeader("Content-Security-Policy")).doesNotContain(m.group(1));
        // the API is JSON, not covered
        var api = mvc.perform(get("/api/public/branding").with(host(SITE))).andReturn().getResponse();
        assertThat(api.getHeader("Content-Security-Policy")).isNull();
    }

    private int login(String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password))).andReturn().getResponse().getStatus();
    }

    private String token(String email, String password) throws Exception {
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password))).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(200);
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        return c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }
}
