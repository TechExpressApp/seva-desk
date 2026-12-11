package com.sevadesk.website;

import com.sevadesk.events.Event;
import com.sevadesk.platform.Tenant;
import org.springframework.web.util.HtmlUtils;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The temple's website as plain text, for "Ask Prabhuji": everything a visitor can read on the site (pages, weekly
 * gatherings, ways to give, contact details) and the upcoming events. Links keep their address so answers can point
 * visitors to the right page.
 */
final class SiteKnowledge {

    private static final Pattern LINK = Pattern.compile("(?is)<a\\s[^>]*?href\\s*=\\s*[\"']([^\"']*)[\"'][^>]*>(.*?)</a>");
    private static final Pattern BREAKS = Pattern.compile("(?i)<br\\s*/?>|</(p|div|li|h[1-6]|tr|blockquote|section)>");
    private static final Pattern LIST_ITEM = Pattern.compile("(?i)<li[^>]*>");
    private static final Pattern TAG = Pattern.compile("(?s)<[^>]+>");
    private static final Pattern SCRIPT = Pattern.compile("(?is)<(script|style)[^>]*>.*?</\\1>");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, h:mm a", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);

    private SiteKnowledge() {}

    /** The website itself. It changes only when the temple edits its site, so it is the cacheable part of the prompt. */
    static String website(Tenant temple, SiteSettings site) {
        var out = new StringBuilder();
        line(out, "Temple: " + temple.getName());
        line(out, temple.getTagline());
        var c = site.contact();
        line(out, label("Address", c.address()));
        line(out, label("Phone", c.phone()));
        line(out, label("Email", c.email()));
        line(out, label("Map", c.mapUrl()));
        line(out, label("Calendar of festivals and programs", site.calendarUrl()));
        for (var s : site.social()) line(out, label(s.label(), s.url()));

        section(out, "Home page (/)");
        line(out, site.heroTitle());
        line(out, site.heroText());
        line(out, site.welcomeTitle());
        line(out, text(site.welcomeText()));
        if (site.quote() != null) line(out, "\"" + site.quote() + "\"" + (site.quoteSource() == null ? "" : " - " + site.quoteSource()));
        if (site.gatherings() != null) {
            line(out, "");
            line(out, join(site.gatherings().eyebrow(), site.gatherings().title()) + ":");
            for (var g : site.gatherings().items()) {
                line(out, "- " + g.title() + (g.when() == null ? "" : " (" + g.when() + ")") + ": " + text(g.text())
                        + (g.href() == null ? "" : " Sign up: " + g.href()));
            }
        }
        for (var card : site.initiatives()) {
            line(out, "- " + card.title() + ": " + text(card.text()) + (card.href() == null ? "" : " Page: " + card.href()));
        }
        if (site.founder() != null) {
            var f = site.founder();
            line(out, "");
            line(out, join(f.eyebrow(), f.title()) + ":");
            line(out, f.verse());
            line(out, f.verseMeaning());
            line(out, text(f.body()));
        }

        section(out, "Menu");
        for (var item : site.menu()) {
            line(out, "- " + item.label() + (item.href() == null ? "" : ": " + item.href()));
            if (item.hasChildren()) {
                for (var child : item.children()) line(out, "  - " + child.label() + ": " + child.href());
            }
        }

        if (site.donate() != null) {
            var d = site.donate();
            section(out, "Donate (/donate)");
            line(out, d.heading());
            line(out, text(d.intro()));
            for (var o : d.offline()) line(out, "- " + o.label() + ": " + text(o.detail()));
            for (var o : d.options()) line(out, "- " + o.label() + (o.amount() == null ? "" : ": $" + o.amount().toPlainString()));
            for (var campaign : d.campaigns()) {
                line(out, "- Appeal \"" + campaign.title() + "\": " + text(campaign.text())
                        + (campaign.amount() == null ? "" : " ($" + campaign.amount().toPlainString()
                        + (campaign.alwaysMonthly() ? " a month" : "") + ")"));
            }
        }

        // pages in a fixed order, so the text (and the prompt cache) doesn't change between requests
        for (Map.Entry<String, SiteSettings.Page> e : new TreeMap<>(site.pages()).entrySet()) {
            var page = e.getValue();
            if (page == null) continue;
            String title = page.heading() != null ? page.heading() : page.title();
            section(out, (title == null ? e.getKey() : title) + " (/" + e.getKey() + ")");
            line(out, page.description());
            line(out, text(page.body()));
            if (page.courseSignup() != null) {
                line(out, "Sign up on this page for " + page.courseSignup().course() + "; languages: "
                        + String.join(", ", page.courseSignup().languages().stream().map(SiteSettings.CourseLanguage::name).toList()));
            }
        }
        return out.toString().strip();
    }

    /** Upcoming published events and today's date: these change daily, so they come after the cached part. */
    static String today(List<Event> events, ZoneId zone) {
        var out = new StringBuilder();
        line(out, "Today is " + ZonedDateTime.now(zone).format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH))
                + " (temple time zone " + zone.getId() + ").");
        section(out, "Upcoming events (/events)");
        if (events.isEmpty()) line(out, "No upcoming events are listed on the website right now.");
        for (Event e : events) {
            var start = e.getStartsAt().atZone(zone);
            String when = start.format(WHEN);
            if (e.getEndsAt() != null) {
                var end = e.getEndsAt().atZone(zone);
                when += " to " + (end.toLocalDate().equals(start.toLocalDate()) ? end.format(TIME) : end.format(WHEN));
            }
            line(out, "- " + e.getTitle() + ": " + when + (e.getLocation() == null ? "" : ", " + e.getLocation())
                    + ". Page: /events/" + e.getSlug());
            line(out, indent(text(e.getSummary())));
            line(out, indent(shorten(text(e.getDescription()), 800)));
            if (e.getRegistrationUrl() != null) line(out, indent("Registration: " + e.getRegistrationUrl()));
        }
        return out.toString().strip();
    }

    /** Staff-written HTML as plain text: links become "text (address)", paragraphs and list items new lines. */
    static String text(String html) {
        if (html == null || html.isBlank()) return null;
        String s = SCRIPT.matcher(html).replaceAll(" ");
        Matcher m = LINK.matcher(s);
        var sb = new StringBuilder();
        while (m.find()) {
            String label = TAG.matcher(m.group(2)).replaceAll("").strip();
            String href = m.group(1).strip();
            String link = label.isEmpty() || label.equals(href) ? href : label + " (" + href + ")";
            m.appendReplacement(sb, Matcher.quoteReplacement(link));
        }
        m.appendTail(sb);
        s = BREAKS.matcher(sb.toString()).replaceAll("\n");
        s = LIST_ITEM.matcher(s).replaceAll("- ");
        s = HtmlUtils.htmlUnescape(TAG.matcher(s).replaceAll(""));
        s = s.replace('\u00a0', ' ').replaceAll("[ \\t]+", " ").replaceAll(" *\\n *", "\n").replaceAll("\\n{3,}", "\n\n");
        return s.strip();
    }

    private static String shorten(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max).strip() + "…";
    }

    private static String indent(String s) {
        return s == null ? null : "  " + s.replace("\n", "\n  ");
    }

    private static String label(String label, String value) {
        return value == null || value.isBlank() ? null : label + ": " + value;
    }

    private static String join(String a, String b) {
        return ((a == null ? "" : a + " ") + (b == null ? "" : b)).strip();
    }

    private static void section(StringBuilder out, String title) {
        out.append("\n## ").append(title).append('\n');
    }

    private static void line(StringBuilder out, String s) {
        if (s != null) out.append(s).append('\n');
    }
}
