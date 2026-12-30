package com.sevadesk.website;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Reading a channel's public YouTube feed (a saved copy of ISKCON Somerset's) and spotting a live stream. */
class YouTubeFeedTests {

    @Test
    void readsTheLatestVideosFromTheFeed() throws Exception {
        byte[] xml;
        try (var in = getClass().getResourceAsStream("/youtube/feed.xml")) {
            xml = in.readAllBytes();
        }
        var videos = YouTubeFeed.parse(xml);
        assertThat(videos).hasSize(15);
        var first = videos.getFirst();
        assertThat(first.id()).matches("[A-Za-z0-9_-]{11}");
        assertThat(first.title()).isNotBlank().isNotEqualTo("ISKCON Somerset");    // the channel's own title is skipped
        assertThat(first.published()).isNotNull();
        assertThat(first.thumbnail()).isEqualTo("https://i.ytimg.com/vi/" + first.id() + "/mqdefault.jpg");
    }

    @Test
    void readsTheChannelPageWhenTheFeedIsDown() throws Exception {
        String page = """
                <html><script>var ytInitialData = {"contents":{"richGridRenderer":{"contents":[
                  {"richItemRenderer":{"content":{"lockupViewModel":{"contentId":"cK4jx9-MQiU",
                    "contentType":"LOCKUP_CONTENT_TYPE_VIDEO",
                    "metadata":{"lockupMetadataViewModel":{"title":{"content":"Sunday Feast Lecture "}}}}}}},
                  {"richItemRenderer":{"content":{"lockupViewModel":{"contentId":"PLabcdefghij",
                    "contentType":"LOCKUP_CONTENT_TYPE_PLAYLIST",
                    "metadata":{"lockupMetadataViewModel":{"title":{"content":"A playlist"}}}}}}},
                  {"richItemRenderer":{"content":{"videoRenderer":{"videoId":"AbC_123-xyz",
                    "title":{"runs":[{"text":"Gaura Arati"}]}}}}},
                  {"richItemRenderer":{"content":{"lockupViewModel":{"contentId":"cK4jx9-MQiU",
                    "contentType":"LOCKUP_CONTENT_TYPE_VIDEO",
                    "metadata":{"lockupMetadataViewModel":{"title":{"content":"Same video again"}}}}}}}
                ]}}};</script><script>var other = {"x":1};</script></html>""";
        var videos = YouTubeFeed.parseChannelPage(page.getBytes(StandardCharsets.UTF_8));
        assertThat(videos).extracting(YouTubeFeed.Video::id).containsExactly("cK4jx9-MQiU", "AbC_123-xyz");
        assertThat(videos.getFirst().title()).isEqualTo("Sunday Feast Lecture");
        assertThat(videos.getFirst().published()).isNull();
        assertThat(YouTubeFeed.parseChannelPage("<html>no data</html>".getBytes(StandardCharsets.UTF_8))).isEmpty();

        String saved = System.getenv("YT_CHANNEL_PAGE");                    // a real saved page, when checking by hand
        if (saved != null) {
            var real = YouTubeFeed.parseChannelPage(java.nio.file.Files.readAllBytes(java.nio.file.Path.of(saved)));
            real.forEach(v -> System.out.println("YT " + v.id() + " " + v.title()));
            assertThat(real).isNotEmpty();
        }
    }

    @Test
    void refusesDoctypesSoAFeedCantReadServerFiles() {
        String evil = "<?xml version=\"1.0\"?><!DOCTYPE f [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><feed><entry>"
                + "<yt:videoId>abcdefghijk</yt:videoId><title>&x;</title></entry></feed>";
        assertThatThrownBy(() -> YouTubeFeed.parse(evil.getBytes(StandardCharsets.UTF_8))).isInstanceOf(Exception.class);
    }

    @Test
    void findsTheLiveStreamOnlyWhenLive() {
        String live = "<link rel=\"canonical\" href=\"https://www.youtube.com/watch?v=AbC_123-xyz\">...\"isLiveNow\":true...";
        assertThat(YouTubeFeed.liveVideo(live.getBytes(StandardCharsets.UTF_8))).isEqualTo("AbC_123-xyz");
        String offline = "<link rel=\"canonical\" href=\"https://www.youtube.com/channel/UCGPUyHUEKW97rL5IhkO67Yg\">";
        assertThat(YouTubeFeed.liveVideo(offline.getBytes(StandardCharsets.UTF_8))).isNull();
    }

    @Test
    void ignoresBadChannelIdsWithoutCallingYouTube() {
        var feed = new YouTubeFeed(true);
        assertThat(feed.of("not-a-channel").isEmpty()).isTrue();
        assertThat(feed.of(null).isEmpty()).isTrue();
    }
}
