package com.sevadesk.greetings;

import java.time.LocalDate;

/** Lets tests outside the package check the birthday rule. */
public final class BirthdayGreetingsAccess {
    private BirthdayGreetingsAccess() {}

    public static boolean isBirthday(LocalDate born, LocalDate today) {
        return BirthdayGreetings.isBirthday(born, today);
    }
}
