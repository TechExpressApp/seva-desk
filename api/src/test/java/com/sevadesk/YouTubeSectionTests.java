package com.sevadesk;

import com.sevadesk.website.YouTubeFeed;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** The home page shows the temple's YouTube videos above the footer, and the live stream while it is live. */
class YouTubeSectionTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";
    static final String CHANNEL = "UCGPUyHUEKW97rL5IhkO67Yg";

    @Autowired MockMvc mvc;
    @MockitoBean YouTubeFeed feed;

    @Test
    void theLatestVideosAndTheLiveStreamAreShown() throws Exception {
        var videos = List.of(new YouTubeFeed.Video("AbCdEfGhIjK", "Srimad Bhagavatam Class | SB 1.12.6", Instant.parse("2026-12-29T14:23:21Z")),
                new YouTubeFeed.Video("ZyXwVuTsRqP", "Sunday Love Feast", Instant.parse("2026-12-27T20:00:00Z")));
        when(feed.of(CHANNEL)).thenReturn(new YouTubeFeed.Videos(videos, "LiVe1234567"));
        String page = home();
        assertThat(page).contains("Watch on YouTube").contains("See all on YouTube")
                .contains("https://www.youtube.com/@iskconsomerset")
                .contains("https://i.ytimg.com/vi/AbCdEfGhIjK/mqdefault.jpg").contains("data-yt=\"ZyXwVuTsRqP\"")
                .contains("Srimad Bhagavatam Class | SB 1.12.6")
                .contains("Live now").contains("https://www.youtube-nocookie.com/embed/LiVe1234567");
        // above the footer
        assertThat(page.indexOf("id=\"videos\"")).isLessThan(page.indexOf("<footer"));

        // not live: no live player
        when(feed.of(CHANNEL)).thenReturn(new YouTubeFeed.Videos(videos, null));
        assertThat(home()).contains("AbCdEfGhIjK").doesNotContain("Live now");

        // YouTube unreachable on the first visit: no empty section
        when(feed.of(CHANNEL)).thenReturn(new YouTubeFeed.Videos(List.of(), null));
        assertThat(home()).doesNotContain("id=\"videos\"");
    }

    private String home() throws Exception {
        return mvc.perform(get("/").with(host(SITE))).andReturn().getResponse().getContentAsString();
    }
}
