package com.sevadesk.seva;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Priest / Pujari services for staff: services, priests and their hours, and the bookings visitors ask for. */
@RestController
@RequestMapping("/api/seva")
@PreAuthorize("hasAnyRole('ADMIN','PRIEST')")
class PriestServiceController {

    record ApproveForm(UUID priestId, BigDecimal amount, @Size(max = 1000) String note) {}

    record ReasonForm(@Size(max = 1000) String reason, BigDecimal refund) {}

    record Overview(List<PriestServices.PriestService> services, List<PriestServices.Priest> priests, boolean paymentsEnabled,
                    String websiteUrl) {}

    private final PriestServices seva;

    PriestServiceController(PriestServices seva) {
        this.seva = seva;
    }

    @GetMapping
    Overview overview() {
        return new Overview(seva.services(false), seva.priests(false), seva.paymentsEnabled(), baseUrl() + "/priest-services");
    }

    @PostMapping("/services")
    @ResponseStatus(HttpStatus.CREATED)
    PriestServices.PriestService addService(@Valid @RequestBody PriestServices.ServiceForm f) {
        return seva.saveService(null, f);
    }

    @PutMapping("/services/{id}")
    PriestServices.PriestService saveService(@PathVariable UUID id, @Valid @RequestBody PriestServices.ServiceForm f) {
        return seva.saveService(id, f);
    }

    @DeleteMapping("/services/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteService(@PathVariable UUID id) {
        seva.deleteService(id);
    }

    @PostMapping("/priests")
    @ResponseStatus(HttpStatus.CREATED)
    PriestServices.Priest addPriest(@Valid @RequestBody PriestServices.PriestForm f) {
        return seva.savePriest(null, f);
    }

    @PutMapping("/priests/{id}")
    PriestServices.Priest savePriest(@PathVariable UUID id, @Valid @RequestBody PriestServices.PriestForm f) {
        return seva.savePriest(id, f);
    }

    @DeleteMapping("/priests/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deletePriest(@PathVariable UUID id) {
        seva.deletePriest(id);
    }

    /** Free start times for a service on a day (and which priests are free then) */
    @GetMapping("/slots")
    List<PriestServices.Slot> slots(@RequestParam UUID serviceId, @RequestParam LocalDate date) {
        return seva.slots(serviceId, date, null);
    }

    /** status: REQUESTED, APPROVED, PAID, DECLINED, CANCELLED, or none for all; from: the first day (default today) */
    @GetMapping("/bookings")
    List<PriestServices.Booking> bookings(@RequestParam(required = false) PriestServices.Status status,
                                          @RequestParam(required = false) LocalDate from) {
        return seva.bookings(status, from == null ? LocalDate.now().minusDays(1) : from);
    }

    @PostMapping("/bookings/{id}/approve")
    PriestServices.Booking approve(@PathVariable UUID id, @Valid @RequestBody ApproveForm f, @AuthenticationPrincipal Jwt jwt) {
        return seva.approve(id, f.priestId(), f.amount(), f.note(), who(jwt), baseUrl());
    }

    @PostMapping("/bookings/{id}/decline")
    PriestServices.Booking decline(@PathVariable UUID id, @Valid @RequestBody ReasonForm f, @AuthenticationPrincipal Jwt jwt) {
        return seva.decline(id, f.reason(), who(jwt));
    }

    @PostMapping("/bookings/{id}/cancel")
    PriestServices.Booking cancel(@PathVariable UUID id, @Valid @RequestBody ReasonForm f, @AuthenticationPrincipal Jwt jwt) {
        return seva.cancel(id, f.reason(), f.refund(), who(jwt));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(com.sevadesk.payments.GiftCheckout.PaymentsUnavailable.class)
    ProblemDetail stripe(com.sevadesk.payments.GiftCheckout.PaymentsUnavailable e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail conflict(IllegalStateException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    private static String baseUrl() {
        return ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
    }

    private static String who(Jwt jwt) {
        if (jwt == null) return null;
        String email = jwt.getClaimAsString("email");
        return email == null ? jwt.getSubject() : email;
    }
}
