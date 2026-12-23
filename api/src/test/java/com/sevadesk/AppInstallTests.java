package com.sevadesk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The public website can be installed as an app on phones, and keeps working offline. */
class AppInstallTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void theManifestNamesTheTempleWithItsOwnIcons() throws Exception {
        String body = mvc.perform(get("/manifest.webmanifest").with(host(SITE)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode m = json.readTree(body);
        assertThat(m.get("name").asText()).isEqualTo("ISKCON Somerset");
        assertThat(m.get("display").asText()).isEqualTo("standalone");
        assertThat(m.get("icons").toString()).contains("/site/app/iskconsomerset/icon-512.png").contains("maskable");
        mvc.perform(get("/site/app/iskconsomerset/icon-192.png").with(host(SITE))).andExpect(status().isOk());

        mvc.perform(get("/").with(host(SITE)))
                .andExpect(content().string(containsString("rel=\"manifest\"")))
                .andExpect(content().string(containsString("/site/app/iskconsomerset/apple-touch-icon.png")));
    }

    @Test
    void theGetTheAppPageOffersTheAndroidDownloadAndTheIphoneHomeScreenSteps() throws Exception {
        mvc.perform(get("/get-the-app").with(host(SITE)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("releases/download/android-app/iskcon-somerset.apk")))
                .andExpect(content().string(containsString("Add to Home Screen")));
        mvc.perform(get("/").with(host(SITE))).andExpect(content().string(containsString("href=\"/get-the-app\"")));

        // the app at /app has its own manifest and home-screen icon, so an iPhone adds it with the temple's name
        JsonNode m = json.readTree(mvc.perform(get("/app.webmanifest").with(host(SITE)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(m.get("start_url").asText()).isEqualTo("/app/");
        assertThat(m.get("scope").asText()).isEqualTo("/app/");
        assertThat(m.get("name").asText()).isEqualTo("ISKCON Somerset");
        mvc.perform(get("/app-icon.png").with(host(SITE)))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/site/app/iskconsomerset/apple-touch-icon.png"));
    }

    @Test
    void theServiceWorkerSavesMenuPagesButNeverPersonalOnes() throws Exception {
        String sw = mvc.perform(get("/sw.js").with(host(SITE)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-cache")))
                .andReturn().getResponse().getContentAsString();
        assertThat(sw).contains("\"/vaishnav-songs\"").contains("\"/gaura-arati\"").contains("\"/offline\"");
        assertThat(sw).contains("gift-shop\\/(cart|checkout|account|thank-you|orders)").contains("^\\/admin");

        mvc.perform(get("/offline").with(host(SITE)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("You're offline")));
    }
}
