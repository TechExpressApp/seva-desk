package com.sevadesk.guesthouse;

import com.sevadesk.payments.GiftCheckout;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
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
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

/** The guest house for staff: rooms, check-in instructions, and approving, rejecting and cancelling bookings. */
@RestController
@RequestMapping("/api/guesthouse")
@PreAuthorize("hasAnyRole('ADMIN','GUEST_HOUSE','FRONT_DESK')")
class GuestHouseController {

    record RoomForm(@NotBlank @Size(max = 120) String name, @Size(max = 4000) String description,
                    @NotNull @DecimalMin("0") BigDecimal pricePerNight, @Min(1) @Max(50) int maxGuests,
                    @Size(max = 4000) String instructions, boolean active) {}

    record SettingsForm(@Size(max = 8000) String instructions, LocalTime checkInTime, LocalTime checkOutTime) {}

    record Decision(@Size(max = 1000) String note) {}

    record CancelForm(@Size(max = 1000) String reason, @DecimalMin("0") BigDecimal refund) {}

    private final GuestHouse house;

    GuestHouseController(GuestHouse house) {
        this.house = house;
    }

    @GetMapping("/rooms")
    List<GuestHouse.Room> rooms() {
        return house.rooms(false);
    }

    @PostMapping("/rooms")
    @ResponseStatus(HttpStatus.CREATED)
    GuestHouse.Room addRoom(@Valid @RequestBody RoomForm f) {
        return house.saveRoom(null, form(f));
    }

    @PutMapping("/rooms/{id}")
    GuestHouse.Room saveRoom(@PathVariable UUID id, @Valid @RequestBody RoomForm f) {
        return house.saveRoom(id, form(f));
    }

    @DeleteMapping("/rooms/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteRoom(@PathVariable UUID id) {
        house.deleteRoom(id);
    }

    @GetMapping("/settings")
    GuestHouse.Settings settings() {
        return house.settings();
    }

    @PutMapping("/settings")
    GuestHouse.Settings saveSettings(@Valid @RequestBody SettingsForm f) {
        return house.saveSettings(new GuestHouse.Settings(f.instructions(), f.checkInTime(), f.checkOutTime()));
    }

    @GetMapping("/availability")
    GuestHouse.Availability availability(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return house.availability(from, to);
    }

    @GetMapping("/bookings")
    List<GuestHouse.Booking> bookings(@RequestParam(required = false) GuestHouse.Status status,
                                      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return house.bookings(status, from, to);
    }

    @PostMapping("/bookings/{id}/approve")
    GuestHouse.Booking approve(@PathVariable UUID id, @Valid @RequestBody(required = false) Decision d, @AuthenticationPrincipal Jwt jwt) {
        return house.approve(id, d == null ? null : d.note(), who(jwt), baseUrl());
    }

    @PostMapping("/bookings/{id}/reject")
    GuestHouse.Booking reject(@PathVariable UUID id, @Valid @RequestBody(required = false) Decision d, @AuthenticationPrincipal Jwt jwt) {
        return house.reject(id, d == null ? null : d.note(), who(jwt));
    }

    @PostMapping("/bookings/{id}/cancel")
    GuestHouse.Booking cancel(@PathVariable UUID id, @Valid @RequestBody CancelForm f, @AuthenticationPrincipal Jwt jwt) {
        return house.cancel(id, f.reason(), f.refund(), who(jwt));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail conflict(IllegalStateException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(GiftCheckout.PaymentsUnavailable.class)
    ProblemDetail stripe(GiftCheckout.PaymentsUnavailable e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, e.getMessage());
    }

    private static GuestHouse.RoomForm form(RoomForm f) {
        return new GuestHouse.RoomForm(f.name(), f.description(), f.pricePerNight(), f.maxGuests(), f.instructions(), f.active());
    }

    static String baseUrl() {
        return ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
    }

    private static String who(Jwt jwt) {
        if (jwt == null) return null;
        String email = jwt.getClaimAsString("email");
        return email == null ? jwt.getSubject() : email;
    }
}
