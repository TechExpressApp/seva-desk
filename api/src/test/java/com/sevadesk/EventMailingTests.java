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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.lang.reflect.Method;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;

/** Staff email a published event to a chosen group; only people who agreed to email get it, and they can unsubscribe. */
class EventMailingTests extends PostgresTestBase {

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
    void anEventEmailReachesOnlyTheChosenPeopleWhoAgreedAndTheyCanUnsubscribe() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String yes = "yes-" + tag + "@example.com";
        String no = "no-" + tag + "@example.com";
        contact("Gauri", tag, yes, true, "SECOND_INITIATED");
        contact("Nanda", tag, no, false, "SECOND_INITIATED");                 // did not agree: never emailed

        String title = "Mail Fest " + tag;
        String starts = Instant.now().plus(20, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS).toString();
        String eventId = call(post("/api/events").contentType(MediaType.APPLICATION_JSON).content(
                "{\"title\":\"" + title + "\",\"startsAt\":\"" + starts + "\",\"status\":\"PUBLISHED\"}"), 201).get("id").asText();

        String audience = "{\"statuses\":[\"SECOND_INITIATED\"]}";
        JsonNode count = call(post("/api/mailings/audience-count").contentType(MediaType.APPLICATION_JSON).content(audience), 200);
        assertThat(json.writeValueAsString(count.get("sample"))).contains(yes).doesNotContain(no);

        JsonNode rendered = call(post("/api/events/" + eventId + "/mailings/render").contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":\"Bring your family\"}"), 200);
        assertThat(rendered.get("subject").asText()).startsWith(title + " – ").contains(" at ");
        assertThat(rendered.get("html").asText()).contains(">Register<").contains(">Sponsor / Donate<").contains("Bring your family");

        JsonNode mailing = call(post("/api/events/" + eventId + "/mailings").contentType(MediaType.APPLICATION_JSON)
                .content("{\"audience\":" + audience + ",\"message\":\"Bring your family\"}"), 201);
        assertThat(mailing.get("total").asInt()).isEqualTo(count.get("people").asInt());

        // the background sender works through the queue
        for (int i = 0; i < count.get("people").asInt() + 5; i++) sendOne();
        var html = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked") ArgumentCaptor<Map<String, String>> headers = ArgumentCaptor.forClass(Map.class);
        verify(mailer).sendHtml(eq(yes), contains(title), anyString(), html.capture(), headers.capture());
        verify(mailer, never()).sendHtml(eq(no), anyString(), anyString(), anyString(), any());
        assertThat(html.getValue()).contains("Hare Krishna, Gauri!");
        assertThat(headers.getValue()).containsKey("List-Unsubscribe");

        JsonNode history = call(get("/api/events/" + eventId + "/mailings"), 200);
        assertThat(history.get(0).get("status").asText()).isEqualTo("DONE");
        assertThat(history.get(0).get("waiting").asInt()).isZero();

        // unsubscribing: the link asks first; confirming turns "OK to email" off
        var link = Pattern.compile("/unsubscribe\\?c=([0-9a-f-]+)&amp;t=([A-Za-z0-9_-]+)").matcher(html.getValue());
        assertThat(link.find()).isTrue();
        mvc.perform(get("/unsubscribe").with(host(SITE)).param("c", link.group(1)).param("t", link.group(2)))
                .andExpect(content().string(containsString("Stop event emails?")));
        assertThat(consent(yes)).isTrue();
        mvc.perform(post("/unsubscribe").with(host(SITE)).param("c", link.group(1)).param("t", "forged"))
                .andExpect(content().string(containsString("Link not recognised")));
        mvc.perform(post("/unsubscribe").with(host(SITE)).param("c", link.group(1)).param("t", link.group(2)))
                .andExpect(content().string(containsString("unsubscribed")));
        assertThat(consent(yes)).isFalse();
    }

    @Test
    void draftsCantBeEmailedAndEmptyGroupsAreExplained() throws Exception {
        String starts = Instant.now().plus(20, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS).toString();
        String draft = call(post("/api/events").contentType(MediaType.APPLICATION_JSON).content(
                "{\"title\":\"Draft mail " + UUID.randomUUID() + "\",\"startsAt\":\"" + starts + "\",\"status\":\"DRAFT\"}"), 201)
                .get("id").asText();
        assertThat(call(post("/api/events/" + draft + "/mailings").contentType(MediaType.APPLICATION_JSON)
                .content("{\"audience\":{\"everyone\":true}}"), 400).get("detail").asText()).contains("Publish the event");
        assertThat(call(post("/api/events/" + draft + "/mailings").contentType(MediaType.APPLICATION_JSON)
                .content("{\"audience\":{}}"), 400).get("detail").asText()).contains("Publish");
    }

    @Test
    void theRegisterAndDonateButtonsCanBeHiddenPerEvent() throws Exception {
        String starts = Instant.now().plus(20, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS).toString();
        String title = "Quiet kirtan " + UUID.randomUUID().toString().substring(0, 8);
        JsonNode e = call(post("/api/events").contentType(MediaType.APPLICATION_JSON).content(
                "{\"title\":\"" + title + "\",\"startsAt\":\"" + starts + "\",\"status\":\"PUBLISHED\",\"showRegister\":false}"), 201);
        assertThat(e.get("showRegister").asBoolean()).isFalse();
        assertThat(e.get("showDonate").asBoolean()).isTrue();                 // left out: shown

        String page = mvc.perform(get(e.get("publicUrl").asText()).with(host(SITE))).andReturn().getResponse().getContentAsString();
        assertThat(page).doesNotContain(">Register<").contains("Sponsor or donate");
        JsonNode email = call(post("/api/events/" + e.get("id").asText() + "/mailings/render")
                .contentType(MediaType.APPLICATION_JSON).content("{}"), 200);
        assertThat(email.get("html").asText()).doesNotContain(">Register<").contains(">Sponsor / Donate<");

        // neither button: no button row at all
        call(put("/api/events/" + e.get("id").asText()).contentType(MediaType.APPLICATION_JSON).content(
                "{\"title\":\"" + title + "\",\"startsAt\":\"" + starts + "\",\"status\":\"PUBLISHED\",\"showRegister\":false,\"showDonate\":false}"), 200);
        page = mvc.perform(get(e.get("publicUrl").asText()).with(host(SITE))).andReturn().getResponse().getContentAsString();
        assertThat(page).doesNotContain(">Register<").doesNotContain("Sponsor or donate");
        email = call(post("/api/events/" + e.get("id").asText() + "/mailings/render")
                .contentType(MediaType.APPLICATION_JSON).content("{}"), 200);
        assertThat(email.get("html").asText()).doesNotContain(">Register<").doesNotContain("Sponsor / Donate");
    }

    private void contact(String first, String tag, String email, boolean consent, String status) throws Exception {
        call(post("/api/contacts").contentType(MediaType.APPLICATION_JSON).content("""
                {"firstName":"%s","lastName":"Mail%s","email":"%s","consentEmail":%s,"devoteeStatus":"%s"}
                """.formatted(first, tag, email, consent, status)), 201, adminToken());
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

    private boolean consent(String email) {
        return Boolean.TRUE.equals(somersetSql().queryForObject("select consent_email from contact where email = ?", Boolean.class, email));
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
