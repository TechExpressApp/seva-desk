package com.sevadesk.platform;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A temple's look and feel, for its website, app and emails. Fonts are null for the standard ones (the website and the
 * app each have their own). Only fonts from {@link #HEADING_FONTS} and {@link #BODY_FONTS} and plain hex colours are
 * ever used, whatever is stored, so a look is safe to write into a page's CSS.
 */
public record Look(String primaryColor, String accentColor, String softColor, String headingFont, String bodyFont,
                   Corners corners, TextSize textSize) {

    /** How round boxes, fields and buttons are; roundness multiplies the normal corner radius. */
    public enum Corners {
        SQUARE(0), STANDARD(1), ROUND(1.6);
        private final double roundness;
        Corners(double roundness) { this.roundness = roundness; }
        public double roundness() { return roundness; }
    }

    public enum TextSize {
        STANDARD(100), LARGE(108), LARGEST(116);
        private final int percent;
        TextSize(int percent) { this.percent = percent; }
        public int percent() { return percent; }
    }

    /** Ready-made colours that go together. */
    public record Theme(String name, String primaryColor, String accentColor, String softColor) {}

    public static final List<Theme> THEMES = List.of(
            new Theme("Saffron and maroon", "#8A1C2B", "#F0A030", "#FFF4E3"),
            new Theme("Vrindavan green", "#1F5B3A", "#E0B040", "#F1F6E8"),
            new Theme("Peacock teal", "#0E5A66", "#E3B23C", "#E8F4F3"),
            new Theme("Lotus pink", "#96245C", "#F0B84A", "#FCEFF4"),
            new Theme("Yamuna purple", "#4B2A7B", "#E6B450", "#F4EFFA"),
            new Theme("Sandalwood brown", "#6B3F1D", "#E2A93B", "#FAF2E6"));

    /** Google Fonts offered for headings and for text. */
    public static final List<String> HEADING_FONTS = List.of("Marcellus", "Cinzel", "Cormorant Garamond", "EB Garamond",
            "Lora", "Playfair Display", "Poppins");
    public static final List<String> BODY_FONTS = List.of("Montserrat", "Mukta", "Lora", "Noto Sans", "Nunito",
            "Open Sans", "Poppins", "Source Sans 3");

    private static final String HEX = "#[0-9A-Fa-f]{6}";

    public Look {
        if (headingFont != null && !HEADING_FONTS.contains(headingFont)) headingFont = null;
        if (bodyFont != null && !BODY_FONTS.contains(bodyFont)) bodyFont = null;
        corners = corners == null ? Corners.STANDARD : corners;
        textSize = textSize == null ? TextSize.STANDARD : textSize;
    }

    /** The stored choices over the temple's original colours. */
    static Look of(Map<String, Object> stored, String primary, String accent, String soft) {
        if (stored == null) return new Look(primary, accent, soft, null, null, null, null);
        return new Look(color(stored, "primaryColor", primary), color(stored, "accentColor", accent),
                color(stored, "softColor", soft), text(stored, "headingFont"), text(stored, "bodyFont"),
                pick(Corners.class, text(stored, "corners")), pick(TextSize.class, text(stored, "textSize")));
    }

    public Map<String, Object> toMap() {
        var m = new LinkedHashMap<String, Object>();
        m.put("primaryColor", primaryColor);
        m.put("accentColor", accentColor);
        m.put("softColor", softColor);
        if (headingFont != null) m.put("headingFont", headingFont);
        if (bodyFont != null) m.put("bodyFont", bodyFont);
        m.put("corners", corners.name());
        m.put("textSize", textSize.name());
        return m;
    }

    /** What makes these colours hard to read, in words for the administrator; null when they are fine. */
    public String problem() {
        for (String c : new String[] {primaryColor, accentColor, softColor}) {
            if (c == null || !c.matches(HEX)) return "Choose all three colors.";
        }
        if (contrast(primaryColor, "#FFFFFF") < 4.5) {
            return "The main color is too light: white text on it would be hard to read. Choose a darker one.";
        }
        if (contrast(primaryColor, softColor) < 4.5) {
            return "The background tint is too dark for text in the main color. Choose a lighter one.";
        }
        if (contrast(accentColor, primaryColor) < 2.5 || contrast(accentColor, "#1A1A22") < 4.5) {
            return "The accent color is too close to the main color, or too dark. Choose a brighter one.";
        }
        return null;
    }

    /** The Google Fonts stylesheet for these fonts, with the given ones where the standard is used. */
    public String fontsUrl(String standardHeading, String standardBody) {
        return googleFonts(List.of(headingFont == null ? standardHeading : headingFont),
                List.of(bodyFont == null ? standardBody : bodyFont));
    }

    /** Every font on offer, to preview them. */
    public static String allFontsUrl() {
        return googleFonts(HEADING_FONTS, BODY_FONTS);
    }

    private static String googleFonts(List<String> headings, List<String> bodies) {
        return "https://fonts.googleapis.com/css2?" + Stream.concat(headings.stream(), bodies.stream()).distinct()
                .map(f -> "family=" + f.replace(' ', '+') + (bodies.contains(f) ? ":wght@400;500;600;700" : ""))
                .collect(Collectors.joining("&")) + "&display=swap";
    }

    /** WCAG contrast, from 1 (the same) to 21 (black on white). */
    static double contrast(String a, String b) {
        double x = luminance(a), y = luminance(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }

    private static double luminance(String hex) {
        double[] weight = {0.2126, 0.7152, 0.0722};
        double sum = 0;
        for (int i = 0; i < 3; i++) {
            double c = Integer.parseInt(hex.substring(1 + 2 * i, 3 + 2 * i), 16) / 255.0;
            sum += weight[i] * (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
        }
        return sum;
    }

    private static String color(Map<String, Object> m, String key, String fallback) {
        String v = text(m, key);
        return v != null && v.matches(HEX) ? v : fallback;
    }

    private static String text(Map<String, Object> m, String key) {
        return m.get(key) instanceof String s ? s : null;
    }

    private static <E extends Enum<E>> E pick(Class<E> type, String name) {
        if (name == null) return null;
        try {
            return Enum.valueOf(type, name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
