package com.sevadesk.website;

import com.sevadesk.platform.Tenant;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin -> Website settings: what an administrator can change on the public website without a new release. */
@RestController
@RequestMapping("/api/website-settings")
@PreAuthorize("hasRole('ADMIN')")
class WebsiteSettingsController {

    record CalendarRequest(String calendarUrl) {}

    private final WebsiteSettings settings;
    private final TenantRepository tenants;

    WebsiteSettingsController(WebsiteSettings settings, TenantRepository tenants) {
        this.settings = settings;
        this.tenants = tenants;
    }

    @GetMapping
    WebsiteSettings.Calendar get() {
        return settings.calendar(temple());
    }

    @PutMapping("/calendar")
    WebsiteSettings.Calendar saveCalendar(@RequestBody CalendarRequest req) {
        settings.saveCalendar(temple(), req.calendarUrl());
        return settings.calendar(temple());
    }

    private Tenant temple() {
        return tenants.findById(TenantContext.require().id()).orElseThrow();
    }
}
