package com.sevadesk.shop;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.Locale;

/**
 * When Maha Prasad pre-orders are collected: at the Sunday feast, from 6:30 PM. Orders placed up to Friday
 * 11:59 PM (temple time) are for that Sunday; later orders are for the Sunday after, giving the kitchen Saturday
 * to prepare.
 */
public final class PrasadPickup {

    public static final String PICKUP_TIME = "6:30 PM";
    public static final String CUTOFF = "Friday 11:59 PM";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US);

    private PrasadPickup() {}

    /** The Sunday an order placed at this moment (in the temple's time zone) is collected on. */
    public static LocalDate sundayFor(ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        LocalDate sunday = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY));
        LocalDate cutoffDay = sunday.minusDays(2);                       // the Friday before
        return today.isAfter(cutoffDay) ? sunday.plusWeeks(1) : sunday;
    }

    /** "Sunday, December 6" */
    public static String day(LocalDate sunday) {
        return DAY.format(sunday);
    }

    /** "Sunday, December 6, from 6:30 PM at the Sunday feast" */
    public static String describe(LocalDate sunday) {
        return day(sunday) + ", from " + PICKUP_TIME + " at the Sunday feast";
    }
}
