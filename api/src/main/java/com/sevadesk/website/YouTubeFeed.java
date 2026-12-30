package com.sevadesk.website;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A temple's latest YouTube videos for the home page, from the channel's public feed (the latest 15 uploads and
 * past live streams; no API key), and the current live stream when there is one. Cached: the feed is read every
 * 30 minutes and "live now" checked every 3, in the background, so the home page never waits for YouTube after the
 * first visit. When the feed fails (YouTube's feed has outages of its own), the latest videos are read from the
 * channel's /videos page instead, without dates; if neither answers, the last good list is kept and it is tried again
 * in 5 minutes.
 */
@Component
public class YouTubeFeed {

    private static final Logger log = LoggerFactory.getLogger(YouTubeFeed.class);
    private static final Duration VIDEOS_EVERY = Duration.ofMinutes(30);
    private static final Duration LIVE_EVERY = Duration.ofMinutes(3);
    private static final Duration RETRY_AFTER_FAILURE = Duration.ofMinutes(5);
    private static final int MAX_VIDEOS = 15;
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();
    private static final Pattern CHANNEL_ID = Pattern.compile("UC[A-Za-z0-9_-]{22}");
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern CANONICAL = Pattern.compile(
            "<link rel=\"canonical\" href=\"https://www\\.youtube\\.com/watch\\?v=([A-Za-z0-9_-]{11})\"");

    public record Video(String id, String title, Instant published) {
        public String thumbnail() { return "https://i.ytimg.com/vi/" + id + "/mqdefault.jpg"; }
        public String url() { return "https://www.youtube.com/watch?v=" + id; }
    }

    /** liveId: the video being streamed right now, or null */
    public record Videos(List<Video> videos, String liveId) {
        public boolean isEmpty() { return videos.isEmpty() && liveId == null; }
    }

    private static final class Channel {
        volatile List<Video> videos = List.of();
        volatile String liveId;
        volatile Instant videosAt = Instant.EPOCH;
        volatile Instant liveAt = Instant.EPOCH;
        final AtomicBoolean refreshing = new AtomicBoolean();
    }

    private final Map<String, Channel> channels = new ConcurrentHashMap<>();
    /** sevadesk.website.youtube: false keeps the server from calling YouTube (tests) */
    private final boolean enabled;

    YouTubeFeed(@org.springframework.beans.factory.annotation.Value("${sevadesk.website.youtube:true}") boolean enabled) {
        this.enabled = enabled;
    }
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    /** @return the channel's videos (empty when the channel id is missing or YouTube hasn't answered yet) */
    public Videos of(String channelId) {
        if (!enabled || channelId == null || !CHANNEL_ID.matcher(channelId).matches()) return new Videos(List.of(), null);
        Channel c = channels.computeIfAbsent(channelId, k -> new Channel());
        Instant now = Instant.now();
        boolean stale = c.videosAt.plus(VIDEOS_EVERY).isBefore(now) || c.liveAt.plus(LIVE_EVERY).isBefore(now);
        if (stale && c.refreshing.compareAndSet(false, true)) {
            Runnable refresh = () -> {
                try {
                    refresh(channelId, c);
                } finally {
                    c.refreshing.set(false);
                }
            };
            if (c.videosAt.equals(Instant.EPOCH)) refresh.run();          // first visit: wait for it (a few seconds at most)
            else Thread.ofVirtual().start(refresh);
        }
        return new Videos(c.videos, c.liveId);
    }

    private void refresh(String channelId, Channel c) {
        Instant now = Instant.now();
        if (c.videosAt.plus(VIDEOS_EVERY).isBefore(now)) {
            List<Video> found = List.of();
            try {
                found = parse(get("https://www.youtube.com/feeds/videos.xml?channel_id=" + channelId));
            } catch (Exception e) {
                log.warn("Could not read the YouTube feed for {}: {}; trying the channel page", channelId, e.toString());
            }
            if (found.isEmpty()) {
                try {
                    found = parseChannelPage(get("https://www.youtube.com/channel/" + channelId + "/videos"));
                } catch (Exception e) {
                    log.warn("Could not read the YouTube channel page for {}: {}", channelId, e.toString());
                }
            }
            if (!found.isEmpty()) {
                c.videos = found;
                c.videosAt = now;                                           // fresh again in 30 minutes
            } else {
                c.videosAt = now.minus(VIDEOS_EVERY).plus(RETRY_AFTER_FAILURE);   // keep the old list; retry in 5
            }
        }
        if (c.liveAt.plus(LIVE_EVERY).isBefore(now)) {
            try {
                c.liveId = liveVideo(get("https://www.youtube.com/channel/" + channelId + "/live"));
            } catch (Exception e) {
                c.liveId = null;
            }
            c.liveAt = now;
        }
    }

    private byte[] get(String url) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(6))
                .header("User-Agent", "Mozilla/5.0 (compatible; SevaDesk)").header("Accept-Language", "en-US")
                .GET().build();
        var res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        if (res.statusCode() != 200) throw new IllegalStateException("HTTP " + res.statusCode());
        return res.body();
    }

    /** The video id when the channel's /live page shows a stream that is live now. */
    static String liveVideo(byte[] page) {
        String html = new String(page, java.nio.charset.StandardCharsets.UTF_8);
        if (!html.contains("\"isLiveNow\":true")) return null;
        Matcher m = CANONICAL.matcher(html);
        return m.find() ? m.group(1) : null;
    }

    static List<Video> parse(byte[] xml) throws Exception {
        var f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        var doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        NodeList entries = doc.getElementsByTagName("entry");
        List<Video> videos = new ArrayList<>();
        for (int i = 0; i < entries.getLength(); i++) {
            var e = (Element) entries.item(i);
            String id = text(e, "yt:videoId");
            String title = text(e, "title");
            String published = text(e, "published");
            if (id == null || !VIDEO_ID.matcher(id).matches() || title == null) continue;
            Instant when = null;
            try {
                if (published != null) when = OffsetDateTime.parse(published).toInstant();
            } catch (RuntimeException ignored) {
                // leave the date out
            }
            videos.add(new Video(id, title.strip(), when));
        }
        return List.copyOf(videos);
    }

    /**
     * The latest videos from the channel's /videos page (the ytInitialData JSON in it), for when the feed is down.
     * Reads both the current layout (lockupViewModel) and the older one (videoRenderer). No dates on this page.
     */
    static List<Video> parseChannelPage(byte[] page) throws Exception {
        String html = new String(page, java.nio.charset.StandardCharsets.UTF_8);
        int at = html.indexOf("ytInitialData");
        if (at < 0) return List.of();
        int start = html.indexOf('{', at);
        if (start < 0) return List.of();
        com.fasterxml.jackson.databind.JsonNode data;
        try (var parser = JSON.getFactory().createParser(html.substring(start))) {
            data = JSON.readTree(parser);                                   // reads the one object, ignores the rest
        }
        if (data == null) return List.of();
        var videos = new java.util.LinkedHashMap<String, Video>();
        for (var lockup : data.findValues("lockupViewModel")) {
            String type = lockup.path("contentType").asText("");
            if (!type.isEmpty() && !type.equals("LOCKUP_CONTENT_TYPE_VIDEO")) continue;
            String id = lockup.path("contentId").asText(null);
            String title = lockup.path("metadata").path("lockupMetadataViewModel").path("title").path("content").asText(null);
            add(videos, id, title);
        }
        for (var r : data.findValues("videoRenderer")) {
            String title = r.path("title").path("runs").path(0).path("text").asText(null);
            if (title == null) title = r.path("title").path("simpleText").asText(null);
            add(videos, r.path("videoId").asText(null), title);
        }
        return videos.values().stream().limit(MAX_VIDEOS).toList();
    }

    private static void add(Map<String, Video> videos, String id, String title) {
        if (id == null || !VIDEO_ID.matcher(id).matches() || title == null || title.isBlank()) return;
        videos.putIfAbsent(id, new Video(id, title.strip(), null));
    }

    private static String text(Element parent, String tag) {
        NodeList n = parent.getElementsByTagName(tag);
        return n.getLength() == 0 ? null : n.item(0).getTextContent();
    }
}
