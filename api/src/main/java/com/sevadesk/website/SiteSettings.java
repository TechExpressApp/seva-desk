package com.sevadesk.website;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

/**
 * A temple's public website, stored as JSON in tenant.site. Everything a temple would want to change
 * without a developer lives here: menu, contact details, home page text and the content of each page.
 * Page bodies are HTML written by the temple's own staff.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SiteSettings(
        String logoFull,
        String heroTitle,
        String heroText,
        String heroImage,
        String heroImageAlt,
        String mantra,
        String quote,
        String quoteSource,
        String welcomeTitle,
        String welcomeText,
        Gatherings gatherings,
        List<Card> initiatives,
        Founder founder,
        List<MenuItem> menu,
        Contact contact,
        List<Link> social,
        String calendarUrl,
        Map<String, Page> pages,
        Donate donate,
        Chat chat,
        Apps apps,
        YouTube youtube) {

    /**
     * The temple's YouTube channel, shown above the footer of the home page: the latest videos and past live
     * streams, and the live stream while the temple is live (optional). channelId: the channel's id (starts "UC");
     * url: the channel page for "See all on YouTube".
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record YouTube(String channelId, String url, String title) {}

    /**
     * The temple's phone apps, shown on the /get-the-app page (optional; leave it out and the page is not found).
     * androidApk: the download address of the signed Android app (.apk), e.g. the GitHub release the Android build
     * publishes; googlePlay / appStore: the store pages, once the app is listed there. iPhone users without an App
     * Store link are shown how to add the web app (/app) to their home screen.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Apps(String androidApk, String googlePlay, String appStore) {}

    /**
     * The "Ask Prabhuji" question box on every page (optional; leave it out to switch the box off for this temple).
     * name: the box's title; greeting: its first message; suggestions: example questions shown as buttons.
     * The box also needs ANTHROPIC_API_KEY on the server.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Chat(String name, String greeting, List<String> suggestions) {
        public Chat {
            name = name == null || name.isBlank() ? "Ask Prabhuji" : name;
            suggestions = suggestions == null ? List.of() : List.copyOf(suggestions);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MenuItem(String label, String href, List<MenuItem> children) {
        public boolean hasChildren() { return children != null && !children.isEmpty(); }
        /** A link to another site (opened in a new tab) */
        public boolean external() { return href != null && href.startsWith("http"); }
        /** This item or one of its children is the page at path */
        public boolean contains(String path) {
            return path != null && (path.equals(href) || (children != null && children.stream().anyMatch(c -> c.contains(path))));
        }
        boolean links(String url) {
            return url != null && (url.equals(href) || (children != null && children.stream().anyMatch(c -> c.links(url))));
        }
        /** This item with every link to one address changed to another */
        MenuItem relink(String from, String to) {
            return new MenuItem(label, from.equals(href) ? to : href,
                    children == null ? null : children.stream().map(c -> c.relink(from, to)).toList());
        }
    }

    /** The calendar gets its own menu item unless the menu already links to it. */
    public boolean calendarInMenu() {
        return calendarUrl != null && menu != null && menu.stream().anyMatch(m -> m.links(calendarUrl));
    }

    /** These settings with another calendar, also where the menu links to it. */
    SiteSettings withCalendar(String url) {
        var items = calendarUrl == null ? menu : menu.stream().map(m -> m.relink(calendarUrl, url)).toList();
        return new SiteSettings(logoFull, heroTitle, heroText, heroImage, heroImageAlt, mantra, quote, quoteSource,
                welcomeTitle, welcomeText, gatherings, initiatives, founder, items, contact, social, url, pages, donate,
                chat, apps, youtube);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Contact(String phone, String email, String address, String mapUrl) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Link(String label, String url) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Card(String title, String text, String href) {}

    /** "Come together for Weekly Gatherings" at the top of the home page. image is optional (a URL). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Gatherings(String eyebrow, String title, List<Gathering> items) {
        public Gatherings {
            items = items == null ? List.of() : items;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Gathering(String title, String when, String text, String image, String href, String button) {}

    /**
     * The founder section at the bottom of the home page (Srila Prabhupada). body is HTML written by the
     * temple's staff; image is an optional photo URL the temple has the rights to use.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Founder(String eyebrow, String title, String verse, String verseMeaning, String body,
                          String image, String imageAlt, String imageCredit, String imageCreditUrl,
                          String href, String button) {}

    /**
     * registerEvent: show the event registration form at the bottom, with this event chosen (optional).
     * donateCampaign: show this appeal from donate.campaigns (by key) with its giving form, e.g. "new-temple".
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Page(String title, String description, String heading, String body, String registerEvent,
                       String donateCampaign) {}

    /** The /donate page: ways to give, card-giving options (paid through Stripe) and campaigns. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Donate(String heading, String intro, String quote, List<Offline> offline, List<String> frequencies,
                         List<Option> options, String defaultFund, boolean allowOther, boolean coverFees,
                         List<Campaign> campaigns) {
        public Donate {
            offline = offline == null ? List.of() : offline;
            frequencies = frequencies == null || frequencies.isEmpty() ? List.of("ONE_TIME") : frequencies;
            options = options == null ? List.of() : options;
            campaigns = campaigns == null ? List.of() : campaigns;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Offline(String label, String detail) {}

    /** A suggested amount, e.g. "Sunday Feast Prasadam Sponsor", $151, fund "Sunday Feast". */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Option(String label, java.math.BigDecimal amount, String fund) {}

    /**
     * A named appeal with its own button, e.g. 1000 Fortunate Souls: $200 monthly for 25 months.
     * amount null = the donor chooses, from the levels (e.g. "Platinum Patron" $216) or any amount they like;
     * installments null = until the donor cancels.
     * frequencies: let the donor choose how often (e.g. ONE_TIME, MONTHLY, YEARLY); empty = always "frequency".
     * goal: show a progress bar. Raised = raisedBefore (given before SevaDesk, e.g. on the old site)
     * + every recorded gift to the fund; likewise donationsBefore + the number of gifts.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Campaign(String key, String title, String text, String fund, java.math.BigDecimal amount,
                           String frequency, Integer installments, String button, List<Option> levels,
                           List<String> frequencies, java.math.BigDecimal goal, java.math.BigDecimal raisedBefore,
                           Integer donationsBefore) {
        public Campaign {
            levels = levels == null ? List.of() : levels;
            frequencies = frequencies == null ? List.of() : frequencies;
        }

        /** "Monthly" wording applies when the gift is always monthly. */
        public boolean alwaysMonthly() {
            return frequencies.isEmpty() && (frequency == null || "MONTHLY".equals(frequency));
        }
    }

    public SiteSettings {
        initiatives = initiatives == null ? List.of() : initiatives;
        menu = menu == null ? List.of() : menu;
        social = social == null ? List.of() : social;
        pages = pages == null ? Map.of() : pages;
        contact = contact == null ? new Contact(null, null, null, null) : contact;
    }
}
