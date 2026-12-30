package com.sevadesk.platform;

import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;

/**
 * Cleans HTML that staff type into the admin (event descriptions) before the public website shows it
 * unescaped. Keeps ordinary formatting (paragraphs, lists, links, images, tables) and removes scripts,
 * event handlers, styles and javascript: links, so a stolen staff login can't plant code on the site.
 */
public final class SafeHtml {
    private static final Safelist ALLOWED = Safelist.relaxed()
            .addProtocols("a", "href", "http", "https", "mailto", "tel")
            .addProtocols("img", "src", "http", "https")
            .preserveRelativeLinks(true);

    private SafeHtml() {}

    public static String clean(String html) {
        if (html == null || html.isBlank()) return html;
        return Jsoup.clean(html, "https://localhost/", ALLOWED);
    }
}
