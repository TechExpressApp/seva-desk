package com.sevadesk.volunteers;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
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

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Volunteer services for coordinators: create services, and assign qualified devotees to them. */
@RestController
@RequestMapping("/api/volunteer-services")
@PreAuthorize("hasAnyRole('ADMIN','VOLUNTEER_COORDINATOR')")
class VolunteerController {

    record ServiceForm(@NotBlank @Size(max = 120) String name, @NotNull Qualification qualification,
                       @NotNull LocalDate date, @NotNull LocalTime startTime, @NotNull LocalTime endTime,
                       @Min(1) @Max(100) int needed, @Size(max = 500) String notes,
                       VolunteerServices.Repeat repeat, Set<DayOfWeek> days, LocalDate until) {
        VolunteerServices.NewService toNew() {
            return new VolunteerServices.NewService(name, qualification, date, startTime, endTime, needed, notes,
                    repeat, days, until);
        }
    }

    record AssignForm(@NotNull UUID contactId) {}

    record QualificationView(Qualification value, String label, String who) {}

    private final VolunteerServices services;

    VolunteerController(VolunteerServices services) {
        this.services = services;
    }

    @GetMapping
    List<VolunteerServices.ServiceView> list(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        if (to.isBefore(from) || to.isAfter(from.plusDays(62))) throw new IllegalArgumentException("Choose up to two months.");
        return services.list(from, to);
    }

    @GetMapping("/qualifications")
    List<QualificationView> qualifications() {
        return Arrays.stream(Qualification.values()).map(q -> new QualificationView(q, q.label(), q.who())).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Integer> create(@Valid @RequestBody ServiceForm f) {
        return Map.of("created", services.create(f.toNew()));
    }

    @PutMapping("/{id}")
    VolunteerServices.ServiceView update(@PathVariable UUID id, @Valid @RequestBody ServiceForm f) {
        return services.update(id, f.toNew());
    }

    /** following=true: this service and the later ones created with it (a repeating service). */
    @DeleteMapping("/{id}")
    Map<String, Integer> delete(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean following,
                                @AuthenticationPrincipal Jwt jwt) {
        return Map.of("deleted", services.delete(id, following, who(jwt)));
    }

    /** filter: SECOND_INITIATION, FIRST_INITIATION, CORE_DEVOTEE, ANYONE or ALL */
    @GetMapping("/devotees")
    List<VolunteerServices.Devotee> devotees(@RequestParam(defaultValue = "ALL") String filter,
                                             @RequestParam(defaultValue = "") String q) {
        return services.devotees(filter, q);
    }

    @PostMapping("/{id}/assignments")
    VolunteerServices.ServiceView assign(@PathVariable UUID id, @Valid @RequestBody AssignForm f,
                                         @AuthenticationPrincipal Jwt jwt) {
        return services.assign(id, f.contactId(), who(jwt), false);
    }

    @DeleteMapping("/{id}/assignments/{contactId}")
    VolunteerServices.ServiceView unassign(@PathVariable UUID id, @PathVariable UUID contactId) {
        return services.unassign(id, contactId, false);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    private static String who(Jwt jwt) {
        if (jwt == null) return null;
        String email = jwt.getClaimAsString("email");
        return email == null ? jwt.getSubject() : email;
    }
}
