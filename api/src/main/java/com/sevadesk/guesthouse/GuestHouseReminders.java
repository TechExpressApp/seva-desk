package com.sevadesk.guesthouse;

import com.sevadesk.platform.Mailer;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/** Every day at 6 AM (temple time): confirmed guests arriving tomorrow get their check-in instructions. */
@Component
class GuestHouseReminders {

    private static final Logger log = LoggerFactory.getLogger(GuestHouseReminders.class);

    private final GuestHouse house;
    private final TenantRepository tenants;
    private final Mailer mailer;

    GuestHouseReminders(GuestHouse house, TenantRepository tenants, Mailer mailer) {
        this.house = house;
        this.tenants = tenants;
        this.mailer = mailer;
    }

    @Scheduled(cron = "0 0 6 * * *", zone = "${sevadesk.greetings.zone:America/New_York}")
    void sendReminders() {
        if (!mailer.enabled()) return;
        for (var t : tenants.findByActiveTrue()) {
            try {
                TenantContext.runAs(t.toRef(), () -> {
                    int sent = house.sendReminders(LocalDate.now(TenantContext.require().zone()));
                    if (sent > 0) log.info("Sent {} guest house reminders for {}", sent, t.getSlug());
                });
            } catch (RuntimeException e) {
                log.error("Guest house reminders failed for {}: {}", t.getSlug(), e.getMessage());
            }
        }
    }
}
