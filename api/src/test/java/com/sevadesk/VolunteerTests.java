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

import java.time.LocalDate;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Volunteer services: who may do which service, assigning, signing up in the app, emails, repeats. */
class VolunteerTests extends PostgresTestBase {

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
            if (users.findByEmailIgnoreCase("vol-admin@test.local").isEmpty()) {
                users.save(new AppUser("vol-admin@test.local", encoder.encode("admin-password-1"), "Admin", List.of("ADMIN")));
            }
        });
        admin = login("vol-admin@test.local", "admin-password-1", 200);
    }

    @Test
    void servicesGoOnlyToQualifiedDevoteesWithRoomAndNoClash() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        LocalDate day = LocalDate.now().plusDays(10);
        String second = contact("Second" + tag, "SECOND_INITIATED", "second-" + tag + "@example.com");
        String first = contact("First" + tag, "FIRST_INITIATED", null);
        String plain = contact("Plain" + tag, null, null);

        call(post("/api/volunteer-services"), admin, service("Brahmana " + tag, "SECOND_INITIATION", day, "04:30", "05:15", 1, null), 201);
        call(post("/api/volunteer-services"), admin, service("Temple " + tag, "ANYONE", day, "05:00", "06:00", 2, null), 201);
        String brahmana = byName(day, "Brahmana " + tag), temple = byName(day, "Temple " + tag);

        // Brahmana: second initiated only
        call(post("/api/volunteer-services/" + brahmana + "/assignments"), admin, assign(first), 400);
        call(post("/api/volunteer-services/" + brahmana + "/assignments"), admin, assign(plain), 400);
        JsonNode s = call(post("/api/volunteer-services/" + brahmana + "/assignments"), admin, assign(second), 200);
        assertThat(s.get("assigned").get(0).get("contactId").asText()).isEqualTo(second);
        verify(mailer).send(eq("second-" + tag + "@example.com"), contains("Brahmana " + tag), contains("You have been given"));
        // full now (needs 1), and the same devotee can't be in two places at once
        call(post("/api/volunteer-services/" + brahmana + "/assignments"), admin, assign(first), 400);
        JsonNode clash = call(post("/api/volunteer-services/" + temple + "/assignments"), admin, assign(second), 400);
        assertThat(clash.get("detail").asText()).contains("already doing");
        call(post("/api/volunteer-services/" + temple + "/assignments"), admin, assign(plain), 200);   // anyone

        // the devotee lists: Brahmana shows second initiated only; Arati first and second
        String brahmanaList = call(get("/api/volunteer-services/devotees?filter=SECOND_INITIATION&q=" + tag), admin, null, 200).toString();
        assertThat(brahmanaList).contains(second).doesNotContain(first).doesNotContain(plain);
        String aratiList = call(get("/api/volunteer-services/devotees?filter=FIRST_INITIATION&q=" + tag), admin, null, 200).toString();
        assertThat(aratiList).contains(second).contains(first).doesNotContain(plain);

        // Core Devotee: only contacts marked core, whatever their initiation
        String core = contact("Core" + tag, null, null, true);
        call(post("/api/volunteer-services"), admin, service("Core " + tag, "CORE_DEVOTEE", day, "08:00", "09:00", 2, null), 201);
        String coreService = byName(day, "Core " + tag);
        call(post("/api/volunteer-services/" + coreService + "/assignments"), admin, assign(first), 400);
        call(post("/api/volunteer-services/" + coreService + "/assignments"), admin, assign(core), 200);
        String coreList = call(get("/api/volunteer-services/devotees?filter=CORE_DEVOTEE&q=" + tag), admin, null, 200).toString();
        assertThat(coreList).contains(core).doesNotContain(first).doesNotContain(second);

        // removing tells the devotee
        call(delete("/api/volunteer-services/" + brahmana + "/assignments/" + second), admin, null, 200);
        verify(mailer).send(eq("second-" + tag + "@example.com"), contains("Service changed"), contains("no longer scheduled"));

        // a coordinator can't turn a service with an unqualified devotee into a Brahmana service
        JsonNode refused = call(put("/api/volunteer-services/" + temple), admin,
                service("Temple " + tag, "SECOND_INITIATION", day, "05:00", "06:00", 2, null), 400);
        assertThat(refused.get("detail").asText()).contains("Plain" + tag);
    }

    @Test
    void aRepeatingServiceMakesOneSlotPerDayAndCanBeDeletedFromADateOn() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        LocalDate start = LocalDate.now().plusDays(20);
        JsonNode made = call(post("/api/volunteer-services"), admin,
                service("Mangala " + tag, "FIRST_INITIATION", start, "04:30", "05:00", 1, "\"repeat\":\"DAILY\",\"until\":\"" + start.plusDays(6) + "\""), 201);
        assertThat(made.get("created").asInt()).isEqualTo(7);

        JsonNode weekly = call(post("/api/volunteer-services"), admin,
                service("Feast " + tag, "ANYONE", start, "17:00", "19:00", 3,
                        "\"repeat\":\"WEEKLY\",\"days\":[\"" + start.getDayOfWeek() + "\"],\"until\":\"" + start.plusDays(27) + "\""), 201);
        assertThat(weekly.get("created").asInt()).isEqualTo(4);

        // delete from the 4th day on: 4 of the 7 go
        String fourth = byName(start.plusDays(3), "Mangala " + tag);
        assertThat(call(delete("/api/volunteer-services/" + fourth + "?following=true"), admin, null, 200).get("deleted").asInt()).isEqualTo(4);
        assertThat(call(get("/api/volunteer-services?from=" + start + "&to=" + start.plusDays(6)), admin, null, 200).toString()
                .split("Mangala " + tag, -1).length - 1).isEqualTo(3);
    }

    @Test
    void devoteesJoinAnyoneServicesInTheAppButNotOthers() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        LocalDate day = LocalDate.now().plusDays(12);
        call(post("/api/volunteer-services"), admin, service("Cleaning " + tag, "ANYONE", day, "10:00", "11:00", 1, null), 201);
        call(post("/api/volunteer-services"), admin, service("Pujari " + tag, "SECOND_INITIATION", day, "12:00", "13:00", 1, null), 201);
        String cleaning = byName(day, "Cleaning " + tag), pujari = byName(day, "Pujari " + tag);

        String email = "vol-" + tag + "@example.com";
        String devotee = readyDevotee(email);
        call(get("/api/volunteer-services?from=" + day + "&to=" + day), devotee, null, 403);   // not a coordinator

        JsonNode mine = call(get("/api/me/services"), devotee, null, 200);
        assertThat(mine.get("open").toString()).contains("Cleaning " + tag).doesNotContain("Pujari " + tag);
        call(post("/api/me/services/" + pujari + "/signup"), devotee, null, 400);
        call(post("/api/me/services/" + cleaning + "/signup"), devotee, null, 204);
        verify(mailer).send(eq(email), contains("You signed up"), contains("Cleaning " + tag));

        mine = call(get("/api/me/services"), devotee, null, 200);
        assertThat(mine.get("upcoming").get(0).get("name").asText()).isEqualTo("Cleaning " + tag);
        assertThat(mine.get("upcoming").get(0).get("canWithdraw").asBoolean()).isTrue();

        // full for the next devotee (needs 1)
        String other = readyDevotee("vol2-" + tag + "@example.com");
        JsonNode full = call(post("/api/me/services/" + cleaning + "/signup"), other, null, 400);
        assertThat(full.get("detail").asText()).contains("full");

        call(delete("/api/me/services/" + cleaning + "/signup"), devotee, null, 204);
        assertThat(call(get("/api/me/services"), devotee, null, 200).get("upcoming").size()).isZero();
    }

    @Test
    void theWebsiteListsAnyoneServicesWithRoomAndAJoinLinkIntoTheApp() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        LocalDate day = LocalDate.now().plusDays(14);
        call(post("/api/volunteer-services"), admin, service("Garden " + tag, "ANYONE", day, "09:00", "10:00", 2,
                "\"notes\":\"Bring gloves\""), 201);
        call(post("/api/volunteer-services"), admin, service("Kitchen " + tag, "ANYONE", day, "11:00", "12:00", 1, null), 201);
        call(post("/api/volunteer-services"), admin, service("Altar " + tag, "SECOND_INITIATION", day, "13:00", "14:00", 1, null), 201);
        String garden = byName(day, "Garden " + tag), kitchen = byName(day, "Kitchen " + tag);
        String helper = contact("Helper" + tag, null, null);
        call(post("/api/volunteer-services/" + kitchen + "/assignments"), admin, assign(helper), 200);   // now full

        var res = mvc.perform(get("/volunteer").with(host(SITE))).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(200);
        String page = res.getContentAsString();
        assertThat(page).contains("Garden " + tag).contains("Bring gloves").contains("2 places left")
                .contains("/app/services?join=" + garden)
                .doesNotContain("Kitchen " + tag)        // full
                .doesNotContain("Altar " + tag)          // not open to anyone
                .doesNotContain("Helper" + tag);         // who signed up is never shown
    }

    private String contact(String last, String status, String email) throws Exception {
        return contact(last, status, email, false);
    }

    private String contact(String last, String status, String email, boolean core) throws Exception {
        return call(post("/api/contacts"), admin, """
                {"firstName":"Vol","lastName":"%s","email":%s,"devoteeStatus":%s,"coreDevotee":%s,"consentEmail":true,"consentWhatsapp":false}"""
                .formatted(last, email == null ? "null" : "\"" + email + "\"", status == null ? "null" : "\"" + status + "\"", core), 201)
                .get("id").asText();
    }

    private static String service(String name, String q, LocalDate day, String start, String end, int needed, String extra) {
        return """
                {"name":"%s","qualification":"%s","date":"%s","startTime":"%s","endTime":"%s","needed":%d%s}"""
                .formatted(name, q, day, start, end, needed, extra == null ? "" : "," + extra);
    }

    private static String assign(String contactId) {
        return "{\"contactId\":\"" + contactId + "\"}";
    }

    private String byName(LocalDate day, String name) throws Exception {
        for (JsonNode s : call(get("/api/volunteer-services?from=" + day + "&to=" + day), admin, null, 200)) {
            if (s.get("name").asText().equals(name)) return s.get("id").asText();
        }
        throw new AssertionError("no service " + name + " on " + day);
    }

    private String readyDevotee(String email) throws Exception {
        call(post("/api/auth/signup"), null, signUp("Seva", "Devotee", email, "gita-108!"), 202);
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
