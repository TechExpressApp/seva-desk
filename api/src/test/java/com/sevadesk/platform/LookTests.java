package com.sevadesk.platform;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** A temple's look and feel: readable colours, and nothing unexpected reaches a page's CSS. */
class LookTests {

    private static Look colors(String primary, String accent, String soft) {
        return new Look(primary, accent, soft, null, null, null, null);
    }

    @Test
    void everyReadyMadeThemeIsReadable() {
        assertThat(Look.THEMES).allSatisfy(t ->
                assertThat(colors(t.primaryColor(), t.accentColor(), t.softColor()).problem()).as(t.name()).isNull());
        assertThat(colors("#1F3C88", "#D4A72C", "#FBF3DC").problem()).as("ISKCON Somerset").isNull();
    }

    @Test
    void unreadableColoursAreExplained() {
        assertThat(colors("#FFD54A", "#D4A72C", "#FBF3DC").problem()).contains("main color is too light");
        assertThat(colors("#1F3C88", "#D4A72C", "#4060A0").problem()).contains("background tint is too dark");
        assertThat(colors("#1F3C88", "#2A4A99", "#FBF3DC").problem()).contains("accent color");
        assertThat(colors("red", "#D4A72C", "#FBF3DC").problem()).contains("all three");
    }

    @Test
    void onlyKnownFontsAndPlainColoursAreUsed() {
        Look look = Look.of(Map.of("primaryColor", "red;} body{display:none", "headingFont", "Evil'; }", "bodyFont", "Noto Sans",
                "corners", "WAVY", "textSize", "LARGE"), "#1F3C88", "#D4A72C", "#FBF3DC");
        assertThat(look.primaryColor()).isEqualTo("#1F3C88");
        assertThat(look.headingFont()).isNull();
        assertThat(look.corners()).isEqualTo(Look.Corners.STANDARD);
        assertThat(look.textSize()).isEqualTo(Look.TextSize.LARGE);
        assertThat(look.fontsUrl("Marcellus", "Montserrat")).isEqualTo("https://fonts.googleapis.com/css2?family=Marcellus"
                + "&family=Noto+Sans:wght@400;500;600;700&display=swap");
    }
}
