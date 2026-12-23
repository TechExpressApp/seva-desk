package com.sevadesk.website;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sevadesk.platform.Tenant;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Makes the public website installable as an app on phones (a Progressive Web App): the app manifest (name, colours,
 * icons), the service worker that keeps pages working offline, and the page shown when there is no connection.
 */
@Controller
class PwaController {

    /** Changes with every restart (so after each deploy), which makes installed apps pick up the new version. */
    private static final String STARTED = Long.toString(Instant.now().toEpochMilli(), 36);

    private final TenantRepository tenants;
    private final ObjectMapper json;

    PwaController(TenantRepository tenants, ObjectMapper json) {
        this.tenants = tenants;
        this.json = json;
    }

    /** Where the temple's app icons are (static/site/app/{slug}/), or null when it has none of its own. */
    static String iconFolder(String slug) {
        return new ClassPathResource("static/site/app/" + slug + "/icon-512.png").exists() ? "/site/app/" + slug : null;
    }

    @GetMapping(path = "/manifest.webmanifest", produces = "application/manifest+json")
    ResponseEntity<Map<String, Object>> manifest() {
        Tenant t = temple();
        List<Map<String, String>> icons = icons(t);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", "/");
        m.put("name", t.getName());
        m.put("short_name", appName(t));
        m.put("description", t.getTagline() != null ? t.getTagline() : "Events, classes, prasadam and more at " + t.getName() + ".");
        m.put("start_url", "/?app=1");
        m.put("scope", "/");
        m.put("display", "standalone");
        m.put("background_color", "#ffffff");
        m.put("theme_color", color(t.getPrimaryColor(), "#B5462B"));
        m.put("icons", icons);
        m.put("shortcuts", List.of(
                Map.of("name", "Upcoming events", "url", "/events"),
                Map.of("name", "Donate", "url", "/donate")));
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofHours(1))).body(m);
    }

    /**
     * The manifest of the SevaDesk app at /app (sign-in, events, giving, orders…), separate from the website's: on an
     * iPhone, "Add to Home Screen" on /app makes it an app with the temple's name and icon that opens full screen.
     */
    @GetMapping(path = "/app.webmanifest", produces = "application/manifest+json")
    ResponseEntity<Map<String, Object>> appManifest() {
        Tenant t = temple();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", "/app/");
        m.put("name", t.getName());
        m.put("short_name", appName(t));
        m.put("description", "Events, your giving, orders and more at " + t.getName() + ".");
        m.put("start_url", "/app/");
        m.put("scope", "/app/");
        m.put("display", "standalone");
        m.put("background_color", "#ffffff");
        m.put("theme_color", color(t.getPrimaryColor(), "#B5462B"));
        m.put("icons", icons(t));
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofHours(1))).body(m);
    }

    /** The app's home-screen icon on iPhones (the /app page is static, so it asks here for the temple's own). */
    @GetMapping("/app-icon.png")
    ResponseEntity<Void> appIcon() {
        Tenant t = temple();
        String folder = iconFolder(t.getSlug());
        String icon = folder != null ? folder + "/apple-touch-icon.png" : t.getLogoUrl() != null ? t.getLogoUrl() : "/site/lotus.svg";
        return ResponseEntity.status(302).location(java.net.URI.create(icon))
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1))).build();
    }

    private static List<Map<String, String>> icons(Tenant t) {
        String folder = iconFolder(t.getSlug());
        List<Map<String, String>> icons = new ArrayList<>();
        if (folder != null) {
            icons.add(Map.of("src", folder + "/icon-192.png", "sizes", "192x192", "type", "image/png", "purpose", "any"));
            icons.add(Map.of("src", folder + "/icon-512.png", "sizes", "512x512", "type", "image/png", "purpose", "any"));
            icons.add(Map.of("src", folder + "/icon-maskable-512.png", "sizes", "512x512", "type", "image/png",
                    "purpose", "maskable"));
        } else if (t.getLogoUrl() != null) {
            icons.add(Map.of("src", t.getLogoUrl(), "sizes", "any", "purpose", "any"));
        }
        return icons;
    }

    /**
     * The service worker. Pages come from the network when there is one (so they are always current) and from the
     * phone's copy when there isn't; the menu pages (such as the songs) are saved when the app is installed.
     * Personal pages (cart, orders, sign-in), the admin and the API are never saved.
     */
    @GetMapping(path = "/sw.js", produces = "application/javascript")
    ResponseEntity<String> serviceWorker() {
        Tenant t = temple();
        Set<String> pages = new LinkedHashSet<>(List.of("/", "/offline", "/events", "/site/site.css", "/site/lotus.svg"));
        if (t.getLogoUrl() != null && t.getLogoUrl().startsWith("/")) pages.add(t.getLogoUrl());
        var site = json.convertValue(t.getSite() == null ? Map.of() : t.getSite(), SiteSettings.class);
        if (site.logoFull() != null && site.logoFull().startsWith("/")) pages.add(site.logoFull());
        if (site.menu() != null) {
            for (var item : site.menu()) {
                addPage(pages, item.href());
                if (item.children() != null) item.children().forEach(c -> addPage(pages, c.href()));
            }
        }
        String list;
        try {
            list = json.writeValueAsString(pages);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        String version = sha(STARTED + list).substring(0, 12);
        String js = """
                // %s app: works offline with the pages saved on the phone. Generated by SevaDesk.
                const CACHE = 'site-%s';
                const PAGES = %s;
                // never saved: personal pages, payments, the admin and the API
                const NEVER = [/^\\/api\\//, /^\\/admin/, /^\\/app(\\/|$)/, /^\\/actuator/, /^\\/unsubscribe/, /^\\/register\\/thank-you/,
                  /^\\/gift-shop\\/(cart|checkout|account|thank-you|orders)/, /^\\/donate\\/thank-you/, /^\\/sw\\.js/];

                self.addEventListener('install', (event) => {
                  event.waitUntil(caches.open(CACHE)
                    .then((c) => Promise.all(PAGES.map((p) => c.add(p).catch(() => null))))
                    .then(() => self.skipWaiting()));
                });

                self.addEventListener('activate', (event) => {
                  event.waitUntil(caches.keys()
                    .then((keys) => Promise.all(keys.filter((k) => k.startsWith('site-') && k !== CACHE).map((k) => caches.delete(k))))
                    .then(() => self.clients.claim()));
                });

                self.addEventListener('fetch', (event) => {
                  const req = event.request;
                  if (req.method !== 'GET') return;
                  const url = new URL(req.url);
                  if (url.origin !== self.location.origin) return;
                  if (NEVER.some((re) => re.test(url.pathname))) return;

                  if (req.mode === 'navigate') {
                    // pages: the network first (always current), the saved copy when offline
                    event.respondWith(fetch(req).then((res) => {
                      if (res.ok && !res.redirected) {
                        const copy = res.clone();
                        caches.open(CACHE).then((c) => c.put(url.pathname, copy));
                      }
                      return res;
                    }).catch(() => caches.match(url.pathname).then((hit) => hit || caches.match('/offline'))));
                    return;
                  }

                  if (/^\\/(site\\/|gift-shop\\/photos\\/|events\\/flyer\\/)/.test(url.pathname)) {
                    // styles, pictures and flyers: the saved copy straight away, refreshed in the background
                    event.respondWith(caches.open(CACHE).then((c) => c.match(req).then((hit) => {
                      const fresh = fetch(req).then((res) => {
                        if (res.ok) c.put(req, res.clone());
                        return res;
                      }).catch(() => hit);
                      return hit || fresh;
                    })));
                  }
                });
                """.formatted(t.getName().replace("\n", " "), version, list);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .header("Service-Worker-Allowed", "/")
                .body(js);
    }

    /** Shown by the app when the phone is offline and the page hasn't been saved yet. */
    @GetMapping("/offline")
    String offline() {
        return "site/offline";
    }

    /** The name under the app icon: the temple's name when it fits (about 15 letters), else its short name. */
    static String appName(Tenant t) {
        boolean hasShort = t.getShortName() != null && !t.getShortName().isBlank();
        return t.getName().length() <= 15 || !hasShort ? t.getName() : t.getShortName();
    }

    private static void addPage(Set<String> pages, String href) {
        if (href != null && href.startsWith("/") && !href.startsWith("//")) pages.add(href);
    }

    private Tenant temple() {
        return tenants.findById(TenantContext.require().id()).orElseThrow();
    }

    private static String color(String value, String fallback) {
        return value != null && value.matches("#[0-9A-Fa-f]{3,8}") ? value : fallback;
    }

    private static String sha(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
