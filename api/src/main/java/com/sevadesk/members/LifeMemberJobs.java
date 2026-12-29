package com.sevadesk.members;

import com.sevadesk.donors.DonationRecorded;
import com.sevadesk.donors.DonorTotalsChanged;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Keeps life membership up to date: after each donation is saved, after imports and archives, when the app starts
 * (so a deploy catches up), and every morning as a safety net.
 */
@Component
class LifeMemberJobs {

    private static final Logger log = LoggerFactory.getLogger(LifeMemberJobs.class);

    private final LifeMembers members;
    private final TenantRepository tenants;

    LifeMemberJobs(LifeMembers members, TenantRepository tenants) {
        this.members = members;
        this.tenants = tenants;
    }

    @TransactionalEventListener(fallbackExecution = true)
    void on(DonationRecorded e) {
        if (!e.voided()) refreshQuietly();
    }

    @EventListener
    void on(DonorTotalsChanged e) {
        refreshQuietly();
    }

    @EventListener(ApplicationReadyEvent.class)
    void onStart() {
        everyTemple();
    }

    @Scheduled(cron = "0 15 6 * * *", zone = "${sevadesk.greetings.zone:America/New_York}")
    void daily() {
        everyTemple();
    }

    private void everyTemple() {
        for (var t : tenants.findByActiveTrue()) {
            try {
                TenantContext.runAs(t.toRef(), members::refresh);
            } catch (RuntimeException ex) {
                log.error("Life member check failed for {}: {}", t.getSlug(), ex.getMessage());
            }
        }
    }

    /** A failure here never undoes or fails the donation itself. */
    private void refreshQuietly() {
        try {
            members.refresh();
        } catch (RuntimeException ex) {
            log.error("Life member check failed: {}", ex.getMessage());
        }
    }
}
