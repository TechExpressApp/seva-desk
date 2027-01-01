package com.sevadesk.website;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sevadesk.platform.Tenant;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * The temple's website settings: tenant.site, with what an administrator has changed in the app on top
 * (the calendar link, which is new every year).
 */
@Component
class WebsiteSettings {

    static final int MAX_URL = 1000;

    /** calendarUrl: the link the website uses now; changedAt: when it was last changed in the app, or null. */
    record Calendar(String calendarUrl, Instant changedAt) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    WebsiteSettings(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    SiteSettings site(Tenant temple) {
        var site = json.convertValue(temple.getSite() == null ? Map.of() : temple.getSite(), SiteSettings.class);
        var saved = saved(temple);
        return saved == null || saved.calendarUrl() == null ? site : site.withCalendar(saved.calendarUrl());
    }

    Calendar calendar(Tenant temple) {
        var saved = saved(temple);
        return new Calendar(site(temple).calendarUrl(), saved == null ? null : saved.changedAt());
    }

    @Transactional
    void saveCalendar(Tenant temple, String url) {
        jdbc.update("""
                insert into website_settings (tenant_id, calendar_url) values (?, ?)
                on conflict (tenant_id) do update set calendar_url = excluded.calendar_url, updated_at = now()""",
                temple.getId(), check(url));
    }

    private Calendar saved(Tenant temple) {
        List<Calendar> rows = jdbc.query("select calendar_url, updated_at from website_settings where tenant_id = ?",
                (rs, n) -> new Calendar(rs.getString(1), rs.getTimestamp(2).toInstant()), temple.getId());
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** A secure web address; "https://" is added when it was left off. */
    static String check(String typed) {
        String url = typed == null ? "" : typed.strip();
        if (url.isEmpty()) throw bad("Paste the link to the calendar.");
        if (!url.contains("://")) url = "https://" + url;
        if (url.length() > MAX_URL) throw bad("That link is too long.");
        try {
            URI uri = URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || !uri.getHost().contains(".")) {
                throw bad("Use a web link that starts with https://");
            }
        } catch (IllegalArgumentException e) {
            throw bad("That doesn't look like a web link. Copy it again and paste the whole link.");
        }
        return url;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
