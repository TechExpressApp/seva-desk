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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Staff upload an event flyer; the public event page shows it in full and the events list shows a thumbnail. */
class EventFlyerTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";
    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D, 'I', 'H', 'D', 'R'};

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;

    String coordinator;

    @BeforeEach
    void setUp() throws Exception {
        var t = tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow();
        TenantContext.runAs(t.toRef(), () -> {
            if (users.findByEmailIgnoreCase("flyer-events@test.local").isEmpty()) {
                users.save(new AppUser("flyer-events@test.local", encoder.encode("test-password-1"), "Tester",
                        List.of("EVENT_COORDINATOR")));
            }
        });
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"flyer-events@test.local\",\"password\":\"test-password-1\"}")).andReturn().getResponse();
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        coordinator = c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }

    @Test
    void anUploadedFlyerAppearsOnTheEventPageAndCanBeRemoved() throws Exception {
        String title = "Flyer Fest " + UUID.randomUUID().toString().substring(0, 6);
        String starts = Instant.now().plus(10, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS).toString();
        JsonNode event = call(post("/api/events").contentType(MediaType.APPLICATION_JSON).content(
                "{\"title\":\"" + title + "\",\"startsAt\":\"" + starts + "\",\"status\":\"PUBLISHED\"}"), 201);
        String id = event.get("id").asText();
        String page = event.get("publicUrl").asText();
        assertThat(event.get("flyerUrl").isNull()).isTrue();

        JsonNode withFlyer = call(multipart("/api/events/" + id + "/flyer")
                .file(new MockMultipartFile("file", "flyer.png", "image/png", PNG)), 200);
        String flyerUrl = withFlyer.get("flyerUrl").asText();
        assertThat(flyerUrl).startsWith("/events/flyer/" + id + "?v=1");

        mvc.perform(get(flyerUrl).with(host(SITE)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/png"));
        mvc.perform(get(page).with(host(SITE)))
                .andExpect(content().string(containsString("class=\"event-flyer\"")))
                .andExpect(content().string(containsString(flyerUrl.replace("&", "&amp;"))));
        // a shared link (Facebook, WhatsApp) shows the flyer
        assertThat(ogImage(mvc.perform(get(page).with(host(SITE))).andReturn().getResponse().getContentAsString()))
                .isEqualTo("http://www.iskconsomerset.org" + flyerUrl);
        mvc.perform(get("/events").with(host(SITE)))
                .andExpect(content().string(containsString("See details<span> and flyer</span>")));

        // not an image: refused
        call(multipart("/api/events/" + id + "/flyer")
                .file(new MockMultipartFile("file", "flyer.pdf", "application/pdf", "%PDF-1.7".getBytes())), 400);

        JsonNode removed = call(delete("/api/events/" + id + "/flyer"), 200);
        assertThat(removed.get("flyerUrl").isNull()).isTrue();
        mvc.perform(get(page).with(host(SITE))).andExpect(content().string(not(containsString("class=\"event-flyer\""))));
        assertThat(ogImage(mvc.perform(get(page).with(host(SITE))).andReturn().getResponse().getContentAsString()))
                .doesNotContain("/events/flyer/");                 // back to the temple's logo
        mvc.perform(get(flyerUrl).with(host(SITE))).andExpect(status().isNotFound());
    }

    /** The og:image address in a page (the picture social sites show for a shared link). */
    private static String ogImage(String html) {
        var m = java.util.regex.Pattern.compile("property=\"og:image\"\\s+content=\"([^\"]*)\"").matcher(html);
        return m.find() ? org.springframework.web.util.HtmlUtils.htmlUnescape(m.group(1)) : "";
    }

        private JsonNode call(MockHttpServletRequestBuilder req, int expected) throws Exception {
        var res = mvc.perform(req.with(host(SITE)).header(HttpHeaders.AUTHORIZATION, "Bearer " + coordinator))
                .andReturn().getResponse();
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(expected);
        return json.readTree(res.getContentAsString());
    }
}
