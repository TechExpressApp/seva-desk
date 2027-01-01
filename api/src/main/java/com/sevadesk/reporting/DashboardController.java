package com.sevadesk.reporting;

import com.sevadesk.donors.DonationRecorded;
import com.sevadesk.finance.ExpenseRecorded;
import com.sevadesk.platform.TenantContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * The dashboard for administrators and treasurers: the year's balances (see {@link DashboardService}), kept live
 * over Server-Sent Events. Only administrators change the carry forward balance, the fixed assets and the
 * liabilities.
 */
@RestController
@RequestMapping("/api/dashboard")
class DashboardController {

    /** The carry forward balance for the current year; null clears it. May be negative (an overdrawn year). */
    record CarryForwardForm(@Digits(integer = 12, fraction = 2) BigDecimal amount) {}

    record AssetForm(@NotBlank(message = "Enter the asset's name") @Size(max = 120) String name,
                     @NotNull(message = "Enter the value") @PositiveOrZero @Digits(integer = 12, fraction = 2) BigDecimal value,
                     @Size(max = 500) String notes) {}

    record LiabilityForm(@NotBlank(message = "Enter the liability's name") @Size(max = 120) String name,
                         @NotNull(message = "Enter the amount owed") @PositiveOrZero @Digits(integer = 12, fraction = 2) BigDecimal amount,
                         @Size(max = 500) String notes) {}

    /** Published when a dashboard figure an administrator entered changes; the live view refreshes after commit. */
    record Changed(UUID tenantId) {}

    private final DashboardService dashboard;
    private final DashboardStream stream;
    private final FixedAssetRepository assets;
    private final LiabilityRepository liabilities;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    DashboardController(DashboardService dashboard, DashboardStream stream, FixedAssetRepository assets,
                        LiabilityRepository liabilities, JdbcTemplate jdbc, ApplicationEventPublisher events) {
        this.dashboard = dashboard;
        this.stream = stream;
        this.assets = assets;
        this.liabilities = liabilities;
        this.jdbc = jdbc;
        this.events = events;
    }

    // Roles on the endpoints only: the event listeners below also run for Stripe webhooks, with no signed-in user.
    @GetMapping("/summary")
    @PreAuthorize("hasAnyRole('ADMIN','TREASURER')")
    DashboardService.Summary summary() {
        return dashboard.summary();
    }

    /** Server-Sent Events: "summary" with fresh figures whenever a donation, expense or entered figure changes. */
    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("hasAnyRole('ADMIN','TREASURER')")
    SseEmitter stream() throws IOException {
        var emitter = stream.open(TenantContext.require().id());
        emitter.send(SseEmitter.event().name("summary").data(dashboard.summary()));
        return emitter;
    }

    @PutMapping("/carry-forward")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void carryForward(@Valid @RequestBody CarryForwardForm f) {
        String year = DashboardService.currentYear();
        if (f.amount() == null) {
            jdbc.update("delete from year_balance where fiscal_year = ?", year);
        } else {
            jdbc.update("""
                    insert into year_balance (tenant_id, fiscal_year, carry_forward, updated_at) values (?, ?, ?, now())
                    on conflict (tenant_id, fiscal_year) do update set carry_forward = excluded.carry_forward, updated_at = now()
                    """, TenantContext.require().id(), year, f.amount());
        }
        changed();
    }

    @PostMapping("/assets")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    DashboardService.Asset addAsset(@Valid @RequestBody AssetForm f) {
        var a = assets.save(new FixedAsset(f.name(), f.value(), f.notes()));
        changed();
        return view(a);
    }

    @PutMapping("/assets/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    DashboardService.Asset updateAsset(@PathVariable UUID id, @Valid @RequestBody AssetForm f) {
        var a = asset(id);
        a.update(f.name(), f.value(), f.notes());
        changed();
        return view(a);
    }

    @DeleteMapping("/assets/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void deleteAsset(@PathVariable UUID id) {
        assets.delete(asset(id));
        changed();
    }

    @PostMapping("/liabilities")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    DashboardService.Debt addLiability(@Valid @RequestBody LiabilityForm f) {
        var l = liabilities.save(new Liability(f.name(), f.amount(), f.notes()));
        changed();
        return view(l);
    }

    @PutMapping("/liabilities/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    DashboardService.Debt updateLiability(@PathVariable UUID id, @Valid @RequestBody LiabilityForm f) {
        var l = liability(id);
        l.update(f.name(), f.amount(), f.notes());
        changed();
        return view(l);
    }

    @DeleteMapping("/liabilities/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void deleteLiability(@PathVariable UUID id) {
        liabilities.delete(liability(id));
        changed();
    }

    @TransactionalEventListener
    void on(DonationRecorded e) {
        stream.send(e.tenantId(), "summary", dashboard.summary());
    }

    @TransactionalEventListener
    void on(ExpenseRecorded e) {
        stream.send(e.tenantId(), "summary", dashboard.summary());
    }

    @TransactionalEventListener
    void on(Changed e) {
        stream.send(e.tenantId(), "summary", dashboard.summary());
    }

    private void changed() {
        events.publishEvent(new Changed(TenantContext.require().id()));
    }

    private FixedAsset asset(UUID id) {
        return assets.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Asset not found"));
    }

    private Liability liability(UUID id) {
        return liabilities.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Liability not found"));
    }

    private static DashboardService.Debt view(Liability l) {
        return new DashboardService.Debt(l.getId(), l.getName(), l.getAmount(), l.getNotes());
    }

    private static DashboardService.Asset view(FixedAsset a) {
        return new DashboardService.Asset(a.getId(), a.getName(), a.getValue(), a.getNotes());
    }
}
