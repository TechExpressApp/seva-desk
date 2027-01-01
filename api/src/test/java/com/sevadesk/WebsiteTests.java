package com.sevadesk;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sevadesk.platform.AppUser;
import com.sevadesk.platform.AppUserRepository;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import jakarta.servlet.http.Cookie;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The public website for www.iskconsomerset.org, and events flowing from the admin API onto it. */
class WebsiteTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;

    @BeforeEach
    void admin() {
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        TenantContext.runAs(t.toRef(), () -> {
            if (users.findByEmailIgnoreCase("web-admin@test.local").isEmpty()) {
                users.save(new AppUser("web-admin@test.local", encoder.encode("test-password"), "Admin", List.of("ADMIN")));
            }
        });
    }

    @Test
    void homePageHasTheTemplesMenuAndAnAdminLink() throws Exception {
        mvc.perform(get("/").with(host(SITE)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("ISKCON Somerset")))
                .andExpect(content().string(containsString("href=\"/bhakti-vriksha\"")))
                .andExpect(content().string(containsString("Vaishnava Songs")))
                .andExpect(content().string(containsString("href=\"/app/\"")))
                .andExpect(content().string(containsString("\"@type\":\"HinduTemple\"")));
        // the bare domain is the same temple
        mvc.perform(get("/").with(host("iskconsomerset.org"))).andExpect(status().isOk());

        // grouped menu: "Services" opens its list (no page of its own); the calendar is in Festivals, once, in a new tab
        String home = mvc.perform(get("/").with(host(SITE))).andReturn().getResponse().getContentAsString();
        String menu = home.substring(home.indexOf("<nav class=\"menu\""), home.indexOf("</nav>", home.indexOf("<nav class=\"menu\"")));
        assertThat(menu).contains("<span class=\"group\" tabindex=\"0\">Services</span>")
                .contains("href=\"/priest-services\"").contains("href=\"/guest-house\"").contains("href=\"/volunteer\"")
                .contains("href=\"/new-temple-project\"");
        assertThat(menu.split("1drv.ms", -1).length - 1).isEqualTo(1);
        assertThat(menu).containsPattern("href=\"https://1drv\\.ms[^\"]*\" target=\"_blank\" rel=\"noopener\"");
    }

    @Test
    void anAdminChangesTheCalendarLinkAndTheWebsiteMenuFollows() throws Exception {
        String token = login();
        String body = mvc.perform(get("/api/website-settings").with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String original = json.readTree(body).get("calendarUrl").asText();
        assertThat(original).startsWith("https://1drv.ms/");
        try {
            // "https://" is added when it was left off
            saveCalendar(token, " calendar.example.org/2027?a=1&b=2 ", 200);
            String home = mvc.perform(get("/").with(host(SITE))).andReturn().getResponse().getContentAsString();
            assertThat(home).containsOnlyOnce("href=\"https://calendar.example.org/2027?a=1&amp;b=2\" target=\"_blank\"")
                    .contains("Temple Calendar").doesNotContain("1drv.ms");
            // another temple's website is unchanged
            mvc.perform(get("/").with(host("radhagovinda.localhost")))
                    .andExpect(content().string(not(containsString("calendar.example.org"))));

            for (String wrong : List.of("", "http://calendar.example.org", "javascript://x.org/%0aalert(1)", "not a link", "calendar"))
                saveCalendar(token, wrong, 400);
            mvc.perform(get("/").with(host(SITE))).andExpect(content().string(containsString("calendar.example.org/2027")));
        } finally {
            saveCalendar(token, original, 200);
        }
        mvc.perform(get("/").with(host(SITE))).andExpect(content().string(containsString(original)));
    }

    @Test
    void anAdminChangesTheLookOfTheWebsiteAndApp() throws Exception {
        String token = "Bearer " + login();
        String before = mvc.perform(get("/").with(host(SITE))).andReturn().getResponse().getContentAsString();
        assertThat(before).contains("--brand: #1F3C88;").contains("family=Marcellus&amp;family=Montserrat:wght@400;500;600;700")
                .contains("--round: 1.0;").doesNotContain("--display:");
        try {
            mvc.perform(put("/api/website-settings/look").with(host(SITE)).header(HttpHeaders.AUTHORIZATION, token)
                    .contentType(MediaType.APPLICATION_JSON).content("""
                            {"primaryColor":"#1F5B3A","accentColor":"#E0B040","softColor":"#F1F6E8","headingFont":"Lora",
                             "bodyFont":"Open Sans","corners":"SQUARE","textSize":"LARGE"}""")).andExpect(status().isNoContent());
            assertThat(mvc.perform(get("/").with(host(SITE))).andReturn().getResponse().getContentAsString())
                    .contains("--brand: #1F5B3A; --accent: #E0B040; --soft: #F1F6E8;").contains("--round: 0.0; --btn-radius: 4px;")
                    .contains("--display: 'Lora', Georgia").contains("--body: 'Open Sans',").contains("html { font-size: 108%; }")
                    .contains("family=Lora&amp;family=Open+Sans:wght@400;500;600;700");
            var branding = json.readTree(mvc.perform(get("/api/public/branding").with(host(SITE))).andReturn().getResponse().getContentAsString());
            assertThat(branding.get("primaryColor").asText()).isEqualTo("#1F5B3A");
            assertThat(branding.get("look").get("headingFont").asText()).isEqualTo("Lora");
            // another temple keeps its own look
            mvc.perform(get("/").with(host("radhagovinda.localhost"))).andExpect(content().string(not(containsString("#1F5B3A"))));

            // a colour nobody could read is refused, and the saved look stays
            mvc.perform(put("/api/website-settings/look").with(host(SITE)).header(HttpHeaders.AUTHORIZATION, token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"primaryColor\":\"#FFF0A0\",\"accentColor\":\"#E0B040\",\"softColor\":\"#F1F6E8\"}"))
                    .andExpect(status().isBadRequest()).andExpect(content().string(containsString("too light")));
            mvc.perform(get("/api/website-settings/look").with(host(SITE)).header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(content().string(containsString("\"changed\":true")));
        } finally {
            mvc.perform(delete("/api/website-settings/look").with(host(SITE)).header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isNoContent());
        }
        assertThat(mvc.perform(get("/").with(host(SITE))).andReturn().getResponse().getContentAsString()).contains("--brand: #1F3C88;");
    }

    @Test
    void onlyAdministratorsChangeWebsiteSettings() throws Exception {
        TenantContext.runAs(tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow().toRef(), () -> {
            if (users.findByEmailIgnoreCase("web-events@test.local").isEmpty()) {
                users.save(new AppUser("web-events@test.local", encoder.encode("test-password"), "Events", List.of("EVENT_COORDINATOR")));
            }
        });
        String coordinator = login("web-events@test.local");
        saveCalendar(coordinator, "https://calendar.example.org", 403);
        mvc.perform(delete("/api/website-settings/look").with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + coordinator))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/website-settings").with(host(SITE))).andExpect(status().isUnauthorized());
    }

    private void saveCalendar(String token, String url, int expected) throws Exception {
        mvc.perform(put("/api/website-settings/calendar").with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(java.util.Map.of("calendarUrl", url))))
                .andExpect(status().is(expected));
    }

    @Test
    void publishedEventsAppearOnTheWebsiteImmediatelyAndDraftsDoNot() throws Exception {
        String token = login();
        Instant start = Instant.now().plus(10, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS);

        String published = json.readTree(mvc.perform(post("/api/events").with(host(SITE))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"title":"Govardhan Puja & Annakut","summary":"108 preparations</script>","startsAt":"%s",
                             "location":"Main hall","status":"PUBLISHED"}""".formatted(start)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("slug").asText();

        String draft = json.readTree(mvc.perform(post("/api/events").with(host(SITE))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"title":"Secret Planning Meeting","startsAt":"%s","status":"DRAFT"}""".formatted(start)))
                .andReturn().getResponse().getContentAsString()).get("slug").asText();

        assertThat(published).startsWith("govardhan-puja-annakut-");

        mvc.perform(get("/").with(host(SITE)))
                .andExpect(content().string(containsString("Govardhan Puja &amp; Annakut")))
                .andExpect(content().string(not(containsString("Secret Planning Meeting"))));

        mvc.perform(get("/events/" + published).with(host(SITE)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"@type\":\"Event\"")))
                // text from staff can't break out of the structured-data script block
                .andExpect(content().string(containsString("108 preparations<\\/script>")));

        mvc.perform(get("/events/" + draft).with(host(SITE))).andExpect(status().isNotFound());

        mvc.perform(get("/sitemap.xml").with(host(SITE)))
                .andExpect(content().string(containsString("/events/" + published)))
                .andExpect(content().string(containsString("/bhakti-vriksha")))
                .andExpect(content().string(not(containsString(draft))));
    }

    @Test
    void thePrivacyPolicyIsLinkedInTheFooterOfTemplesThatHaveOne() throws Exception {
        mvc.perform(get("/").with(host(SITE)))
                .andExpect(content().string(containsString("href=\"/privacy-policy\"")));
        mvc.perform(get("/privacy-policy").with(host(SITE)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("What we collect")))
                .andExpect(content().string(containsString("mailto:info@iskconsomerset.org")));
        mvc.perform(get("/").with(host("radhagovinda.localhost")))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("/privacy-policy"))));
        // the app links to it too (sign-in, sign-up and profile)
        mvc.perform(get("/api/public/branding").with(host(SITE)))
                .andExpect(content().string(containsString("\"privacyUrl\":\"/privacy-policy\"")));
        mvc.perform(get("/api/public/branding").with(host("radhagovinda.localhost")))
                .andExpect(content().string(containsString("\"privacyUrl\":null")));
    }

    @Test
    void usTemplesAreOfferedZelleAndIndianTemplesUpi() throws Exception {
        mvc.perform(get("/api/public/branding").with(host(SITE)))
                .andExpect(content().string(containsString("{\"value\":\"ZELLE\",\"label\":\"Zelle\"}")))
                .andExpect(content().string(containsString("{\"value\":\"CHEQUE\",\"label\":\"Check\"}")))
                .andExpect(content().string(not(containsString("\"UPI\""))));
        mvc.perform(get("/api/public/branding").with(host("radhagovinda.localhost")))
                .andExpect(content().string(containsString("{\"value\":\"UPI\",\"label\":\"UPI\"}")))
                .andExpect(content().string(containsString("{\"value\":\"CHEQUE\",\"label\":\"Cheque\"}")))
                .andExpect(content().string(not(containsString("ZELLE"))));

        String token = login();
        String fundId = json.readTree(mvc.perform(post("/api/funds").with(host(SITE))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Zelle Fund %s\",\"taxDeductible\":true}".formatted(java.util.UUID.randomUUID())))
                .andReturn().getResponse().getContentAsString()).get("id").asText();
        mvc.perform(post("/api/donations").with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fundId\":\"%s\",\"amount\":108,\"paymentMode\":\"ZELLE\",\"reference\":\"ZL-2026-118\"}".formatted(fundId)))
                .andExpect(status().isCreated())
                .andExpect(content().string(containsString("\"paymentMode\":\"ZELLE\"")));
    }

    @Test
    void oldSiteUrlsStillWork() throws Exception {
        mvc.perform(get("/bhakti-vriksha").with(host(SITE))).andExpect(status().isOk())
                .andExpect(content().string(containsString("<title>Bhakti Vriksha | ISKCON Somerset</title>")));
        mvc.perform(get("/category/all-products").with(host(SITE))).andExpect(status().isOk());
        mvc.perform(get("/guru-vandana").with(host(SITE))).andExpect(status().isOk());
        mvc.perform(get("/no-such-page").with(host(SITE))).andExpect(status().isNotFound());
    }

    @Test
    void subscribeFormCreatesAContactWithEmailConsent() throws Exception {
        mvc.perform(post("/subscribe").with(host(SITE))
                        .param("firstName", "Radhika").param("lastName", "Sharma")
                        .param("email", "Radhika.Sharma@example.com").param("whatsapp", "+1 732 555 0101")
                        .param("initiatedName", "Radhika devi dasi")
                        .param("spouseName", "Madhav Sharma").param("spouseBirthDate", "1984-03-21")
                        .param("child1Name", "Gopal").param("child1BirthDate", "2014-08-26")
                        .param("child2Name", "").param("child2BirthDate", "")
                        .param("child3Name", "Tulasi").param("child3BirthDate", "2019-11-02"))
                .andExpect(redirectedUrl("/contact-us?subscribed"));

        mvc.perform(get("/api/contacts").param("q", "radhika.sharma@example.com").with(host(SITE))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + login()))
                .andExpect(content().string(containsString("\"consentEmail\":true")))
                .andExpect(content().string(containsString("\"initiatedName\":\"Radhika devi dasi\"")))
                .andExpect(content().string(containsString("\"spouse\":{\"name\":\"Madhav Sharma\",\"birthDate\":\"1984-03-21\"}")))
                // the empty Child 2 row is dropped; Child 3 becomes the second child
                .andExpect(content().string(containsString("\"children\":[{\"name\":\"Gopal\",\"birthDate\":\"2014-08-26\"},{\"name\":\"Tulasi\",\"birthDate\":\"2019-11-02\"}]")))
                .andExpect(content().string(not(containsString("\"empty\""))));

        // bots that fill the hidden field are silently ignored
        mvc.perform(post("/subscribe").with(host(SITE)).param("firstName", "Bot").param("email", "bot@example.com")
                .param("website", "http://spam.example")).andExpect(redirectedUrl("/contact-us?subscribed"));
    }

    @Test
    void adminSavesFamilyBirthdaysAndKeepsDetailsFromTheWebsite() throws Exception {
        String token = login();
        String email = "family-" + java.util.UUID.randomUUID() + "@example.com";
        mvc.perform(post("/subscribe").with(host(SITE)).param("firstName", "Keshav").param("email", email)
                .param("initiatedName", "Keshava das")).andExpect(redirectedUrl("/contact-us?subscribed"));

        String id = json.readTree(mvc.perform(get("/api/contacts").param("q", email).with(host(SITE))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn().getResponse().getContentAsString()).get("content").get(0).get("id").asText();

        // initiated name from the website shows on the contact; the admin form (no customFields) keeps
        // other website details such as where the contact came from
        mvc.perform(get("/api/contacts/" + id).with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(content().string(containsString("\"initiatedName\":\"Keshava das\"")));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/contacts/" + id)
                        .with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                            {"firstName":"Keshav","email":"%s","initiatedName":"Keshava das",
                             "spiritualMaster":"HH Radhanath Swami","devoteeStatus":"FIRST_INITIATED","family":{
                              "spouse":{"name":"Radha","birthDate":"1990-01-15"},
                              "children":[{"name":"Hari","birthDate":"2018-06-01"},{"name":"","birthDate":null}]}}
                            """.formatted(email)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"devoteeStatus\":\"FIRST_INITIATED\"")))
                .andExpect(content().string(containsString("\"spiritualMaster\":\"HH Radhanath Swami\"")))
                .andExpect(content().string(containsString("\"source\":\"website subscribe form\"")))
                .andExpect(content().string(containsString("\"spouse\":{\"name\":\"Radha\",\"birthDate\":\"1990-01-15\"}")))
                .andExpect(content().string(containsString("\"children\":[{\"name\":\"Hari\",\"birthDate\":\"2018-06-01\"}]")));

        // only the four statuses are accepted
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/contacts/" + id)
                        .with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"firstName\":\"Keshav\",\"devoteeStatus\":\"GURU\"}"))
                .andExpect(status().isBadRequest());

        // a fourth child is refused
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/contacts/" + id)
                        .with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                            {"firstName":"Keshav","family":{"children":[{"name":"A"},{"name":"B"},{"name":"C"},{"name":"D"}]}}
                            """))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("\"name\":\"D\""))));
    }

    @Test
    void publicPagesIgnoreStaleSignInCookies() throws Exception {
        mvc.perform(get("/").with(host(SITE)).cookie(new Cookie("SD_TOKEN", "expired-or-garbage")))
                .andExpect(status().isOk());
        // the admin app's startup call and the login itself must work with a stale cookie too
        mvc.perform(get("/api/public/branding").with(host(SITE)).cookie(new Cookie("SD_TOKEN", "expired-or-garbage")))
                .andExpect(status().isOk());
        mvc.perform(post("/api/auth/login").with(host(SITE)).cookie(new Cookie("SD_TOKEN", "expired-or-garbage"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"web-admin@test.local\",\"password\":\"test-password\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void searchEnginesAreKeptOutOfTheAdmin() throws Exception {
        mvc.perform(get("/robots.txt").with(host(SITE)))
                .andExpect(content().string(containsString("Disallow: /app/"))).andExpect(content().string(containsString("Disallow: /admin/")))
                .andExpect(content().string(containsString("Sitemap: http://www.iskconsomerset.org/sitemap.xml")));
    }

    private String login() throws Exception {
        return login("web-admin@test.local");
    }

    private String login(String email) throws Exception {
        String setCookie = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"test-password\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getHeader(HttpHeaders.SET_COOKIE);
        return setCookie.substring(setCookie.indexOf('=') + 1, setCookie.indexOf(';'));
    }
}
