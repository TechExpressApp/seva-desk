package com.sevadesk.website;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A guard against one computer asking a flood of questions under made-up names: each internet address may ask a
 * limited number an hour. (The per-person daily limit and the daily budget are in {@link ChatVisitors}.)
 * Counted in memory: a restart starts the counts again.
 */
@Component
class ChatLimits {

    private final int perAddressPerHour;
    private final Clock clock;
    private final Map<String, ArrayDeque<Instant>> addresses = new ConcurrentHashMap<>();

    @Autowired
    ChatLimits(@Value("${sevadesk.chat.per-address-per-hour:30}") int perAddressPerHour) {
        this(perAddressPerHour, Clock.systemUTC());
    }

    ChatLimits(int perAddressPerHour, Clock clock) {
        this.perAddressPerHour = perAddressPerHour;
        this.clock = clock;
    }

    /** Counts a question from this address if it is allowed. */
    synchronized boolean take(String address) {
        Instant hourAgo = clock.instant().minus(Duration.ofHours(1));
        if (addresses.size() > 10_000) addresses.values().removeIf(q -> q.isEmpty() || q.peekLast().isBefore(hourAgo));
        var asked = addresses.computeIfAbsent(address, k -> new ArrayDeque<>());
        while (!asked.isEmpty() && asked.peekFirst().isBefore(hourAgo)) asked.pollFirst();
        if (asked.size() >= perAddressPerHour) return false;
        asked.addLast(clock.instant());
        return true;
    }
}
