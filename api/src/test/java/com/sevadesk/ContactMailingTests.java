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
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Contacts → Send email: a message, flyer and button to a chosen group such as core devotees or life members. */
class ContactMailingTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired ApplicationContext context;
    @MockitoBean Mailer mailer;

    String staff;

    @BeforeEach
    void setUp() throws Exception {
        clearInvocations(mailer);
        when(mailer.enabled()).thenReturn(true);
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        TenantContext.runAs(t.toRef(), () -> {
            if (users.findByEmailIgnoreCase("mailing-events@test.local").isEmpty()) {
                users.save(new AppUser("mailing-events@test.local", encoder.encode("test-password-1"), "Tester",
                        List.of("EVENT_COORDINATOR")));
            }
        });
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"mailing-events@test.local\",\"password\":\"test-password-1\"}")).andReturn().getResponse();
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        staff = c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }

    @Test
    void anEmailWithAFlyerAndButtonReachesCoreDevoteesAndLifeMembersOnly() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String core = "core-" + tag + "@example.com", life = "life-" + tag + "@example.com";
        String other = "other-" + tag + "@example.com", coreNo = "coreno-" + tag + "@example.com";
        contact("Radha", tag, core, true, true);
        String lifeId = contact("Madhava", tag, life, true, false);
        contact("Gopal", tag, other, true, false);                          // neither group
        contact("Lalita", tag, coreNo, false, true);                        // core devotee who did not agree to email
        call(post("/api/life-members").contentType(MediaType.APPLICATION_JSON)
                .content("{\"contactId\":\"" + lifeId + "\"}"), 201, adminToken());

        // the flyer: uploaded once, then public at /mail/flyer/{id} so email apps can show it
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13};
        var upload = mvc.perform(multipart("/api/mailings/flyers").file(new MockMultipartFile("file", "flyer.png", "image/png", png))
                .with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + staff)).andReturn().getResponse();
        assertThat(upload.getStatus()).as(upload.getContentAsString()).isEqualTo(201);
        JsonNode flyer = json.readTree(upload.getContentAsString());
        String flyerId = flyer.get("id").asText();
        assertThat(flyer.get("url").asText()).endsWith("/mail/flyer/" + flyerId);
        mvc.perform(get("/mail/flyer/" + flyerId).with(host(SITE)))
                .andExpect(status().isOk()).andExpect(content().contentType("image/png")).andExpect(content().bytes(png));
        var notImage = mvc.perform(multipart("/api/mailings/flyers").file(new MockMultipartFile("file", "x.html", "text/html", "<b>".getBytes()))
                .with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + staff)).andReturn().getResponse();
        assertThat(notImage.getStatus()).isEqualTo(400);

        String audience = "{\"coreDevotees\":true,\"lifeMembers\":true}";
        JsonNode count = call(post("/api/mailings/audience-count").contentType(MediaType.APPLICATION_JSON).content(audience), 200);
        assertThat(json.writeValueAsString(count.get("sample"))).doesNotContain(other).doesNotContain(coreNo);

        String content = """
                {"subject":"Kirtan night %s","message":"Join us on Friday.\\nDetails: https://example.org/kirtan",
                 "flyerId":"%s","buttonLabel":"Reserve a seat","buttonUrl":"https://example.org/rsvp"}""".formatted(tag, flyerId);
        JsonNode rendered = call(post("/api/mailings/render").contentType(MediaType.APPLICATION_JSON).content(content), 200);
        assertThat(rendered.get("subject").asText()).isEqualTo("Kirtan night " + tag);
        assertThat(rendered.get("html").asText()).contains("/mail/flyer/" + flyerId).contains(">Reserve a seat<")
                .contains("https://example.org/rsvp").contains("href=\"https://example.org/kirtan\"");

        // a button needs a real web address
        call(post("/api/mailings/render").contentType(MediaType.APPLICATION_JSON)
                .content("{\"subject\":\"x\",\"message\":\"y\",\"buttonLabel\":\"Go\",\"buttonUrl\":\"javascript:alert(1)\"}"), 400);
        call(post("/api/mailings/render").contentType(MediaType.APPLICATION_JSON).content("{\"subject\":\"Nothing\"}"), 400);

        call(post("/api/mailings/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"to\":\"tester-" + tag + "@example.com\",\"content\":" + content + "}"), 204);
        verify(mailer).sendHtml(eq("tester-" + tag + "@example.com"), eq("[Test] Kirtan night " + tag), anyString(), anyString(), any());

        JsonNode mailing = call(post("/api/mailings").contentType(MediaType.APPLICATION_JSON)
                .content("{\"audience\":" + audience + ",\"content\":" + content + "}"), 201);
        assertThat(mailing.get("total").asInt()).isEqualTo(count.get("people").asInt());

        for (int i = 0; i < count.get("people").asInt() + 5; i++) sendOne();
        var html = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendHtml(eq(core), eq("Kirtan night " + tag), anyString(), html.capture(), any());
        verify(mailer).sendHtml(eq(life), eq("Kirtan night " + tag), anyString(), anyString(), any());
        verify(mailer, never()).sendHtml(eq(other), anyString(), anyString(), anyString(), any());
        verify(mailer, never()).sendHtml(eq(coreNo), anyString(), anyString(), anyString(), any());
        assertThat(html.getValue()).contains("Radha").contains(">Reserve a seat<").contains("/unsubscribe?c=");

        JsonNode history = call(get("/api/mailings"), 200);
        assertThat(history.get(0).get("subject").asText()).isEqualTo("Kirtan night " + tag);
        assertThat(history.get(0).get("status").asText()).isEqualTo("DONE");
    }

    @Test
    void frontDeskCannotSendEmailToContacts() throws Exception {
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        TenantContext.runAs(t.toRef(), () -> {
            if (users.findByEmailIgnoreCase("mailing-desk@test.local").isEmpty()) {
                users.save(new AppUser("mailing-desk@test.local", encoder.encode("test-password-1"), "Tester", List.of("FRONT_DESK")));
            }
        });
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"mailing-desk@test.local\",\"password\":\"test-password-1\"}")).andReturn().getResponse();
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        String desk = c.substring(c.indexOf('=') + 1, c.indexOf(';'));
        call(get("/api/mailings"), 403, desk);
    }

    private String contact(String first, String tag, String email, boolean consent, boolean core) throws Exception {
        return call(post("/api/contacts").contentType(MediaType.APPLICATION_JSON).content("""
                {"firstName":"%s","lastName":"Mail%s","email":"%s","consentEmail":%s,"coreDevotee":%s}
                """.formatted(first, tag, email, consent, core)), 201, adminToken()).get("id").asText();
    }

    private String adminToken() throws Exception {
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        TenantContext.runAs(t.toRef(), () -> {
            if (users.findByEmailIgnoreCase("mailing-admin@test.local").isEmpty()) {
                users.save(new AppUser("mailing-admin@test.local", encoder.encode("test-password-1"), "Tester", List.of("ADMIN")));
            }
        });
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"mailing-admin@test.local\",\"password\":\"test-password-1\"}")).andReturn().getResponse();
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        return c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }

    /** Runs one step of the (package-private) background sender for this temple. */
    private void sendOne() throws Exception {
        Object sender = context.getBean(Class.forName("com.sevadesk.mailings.MailingSender"));
        Method m = sender.getClass().getDeclaredMethod("sendOne");
        m.setAccessible(true);
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        TenantContext.runAs(t.toRef(), () -> {
            try {
                m.invoke(sender);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private JsonNode call(MockHttpServletRequestBuilder req, int expected) throws Exception {
        return call(req, expected, staff);
    }

    private JsonNode call(MockHttpServletRequestBuilder req, int expected, String token) throws Exception {
        var res = mvc.perform(req.with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn().getResponse();
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(expected);
        String body = res.getContentAsString();
        return body.isBlank() ? null : json.readTree(body);
    }
}
