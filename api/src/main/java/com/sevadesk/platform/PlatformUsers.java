package com.sevadesk.platform;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Platform users: the SevaDesk provider's own support logins (sevadesk.platform-users, comma separated). They are
 * marked "Platform" on the Users screen, no temple administrator can change, deactivate or reset them, and they
 * get no shop order emails.
 */
@Component
public class PlatformUsers {

    private final Set<String> emails;

    PlatformUsers(@Value("${sevadesk.platform-users:}") String emails) {
        this.emails = Arrays.stream(emails.split(","))
                .map(e -> e.strip().toLowerCase(Locale.ROOT)).filter(e -> !e.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    public boolean is(String email) {
        return email != null && emails.contains(email.strip().toLowerCase(Locale.ROOT));
    }

    public boolean is(AppUser user) {
        return user != null && is(user.getEmail());
    }
}
