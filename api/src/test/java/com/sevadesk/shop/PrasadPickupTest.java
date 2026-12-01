package com.sevadesk.shop;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/** Maha Prasad orders placed up to Friday 11:59 PM are collected that Sunday; later ones the Sunday after. */
class PrasadPickupTest {

    static final ZoneId NJ = ZoneId.of("America/New_York");
    static final LocalDate SUNDAY = LocalDate.of(2026, 12, 6);
    static final LocalDate NEXT_SUNDAY = LocalDate.of(2026, 12, 13);

    @Test
    void ordersUpToFridayNightAreForThatSunday() {
        assertThat(sundayFor("2026-11-30T09:00")).isEqualTo(SUNDAY);    // Monday
        assertThat(sundayFor("2026-12-03T12:00")).isEqualTo(SUNDAY);    // Thursday
        assertThat(sundayFor("2026-12-04T23:59:59")).isEqualTo(SUNDAY); // Friday, last second
    }

    @Test
    void ordersFromSaturdayAreForTheFollowingSunday() {
        assertThat(sundayFor("2026-12-05T00:00")).isEqualTo(NEXT_SUNDAY);  // Saturday midnight
        assertThat(sundayFor("2026-12-06T19:00")).isEqualTo(NEXT_SUNDAY);  // during the Sunday feast
        assertThat(sundayFor("2026-12-07T08:00")).isEqualTo(NEXT_SUNDAY);  // Monday after
    }

    @Test
    void describesThePickup() {
        assertThat(PrasadPickup.describe(SUNDAY)).isEqualTo("Sunday, December 6, from 6:30 PM at the Sunday feast");
    }

    private static LocalDate sundayFor(String localTime) {
        return PrasadPickup.sundayFor(LocalDateTime.parse(localTime).atZone(NJ));
    }
}
