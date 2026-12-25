package com.sevadesk.guesthouse;

import com.sevadesk.payments.GiftCheckout;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** The guest house in the app: rooms and availability, booking requests, and paying for approved bookings. */
@RestController
@RequestMapping("/api/me/guesthouse")
class MyGuestHouseController {

    /** A room as devotees see it (no staff-only check-in details until they are confirmed). */
    record RoomView(UUID id, String name, String description, BigDecimal pricePerNight, int maxGuests) {}

    record Overview(List<RoomView> rooms, LocalTime checkInTime, LocalTime checkOutTime, String currency) {}

    record RequestForm(@NotNull UUID roomId, @NotNull LocalDate checkIn, @NotNull LocalDate checkOut,
                       @Min(1) @Max(50) int guests,
                       @Size(max = 30) @Pattern(regexp = "^$|^\\+?[0-9 ()\\-.]{7,30}$", message = "must be a phone number") String phone,
                       @Size(max = 1000) String note) {}

    private final GuestHouse house;

    MyGuestHouseController(GuestHouse house) {
        this.house = house;
    }

    @GetMapping
    Overview overview() {
        var s = house.settings();
        return new Overview(house.rooms(true).stream()
                .map(r -> new RoomView(r.id(), r.name(), r.description(), r.pricePerNight(), r.maxGuests())).toList(),
                s.checkInTime(), s.checkOutTime(), com.sevadesk.platform.TenantContext.require().currency());
    }

    @GetMapping("/availability")
    GuestHouse.Availability availability(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return house.availability(from, to);
    }

    @GetMapping("/bookings")
    List<GuestHouse.Booking> mine(@AuthenticationPrincipal Jwt jwt) {
        return house.mine(email(jwt));
    }

    @PostMapping("/bookings")
    @ResponseStatus(HttpStatus.CREATED)
    GuestHouse.Booking request(@Valid @RequestBody RequestForm f, @AuthenticationPrincipal Jwt jwt) {
        return house.request(email(jwt), new GuestHouse.Request(f.roomId(), f.checkIn(), f.checkOut(), f.guests(), f.phone(), f.note()));
    }

    /** @return {"url": Stripe's payment page} */
    @PostMapping("/bookings/{id}/pay")
    Map<String, String> pay(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return Map.of("url", house.pay(email(jwt), id, GuestHouseController.baseUrl()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(GiftCheckout.PaymentsUnavailable.class)
    ProblemDetail stripe(GiftCheckout.PaymentsUnavailable e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    private static String email(Jwt jwt) {
        String email = jwt == null ? null : jwt.getClaimAsString("email");
        if (email == null || email.isBlank()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please sign in again.");
        return email.strip().toLowerCase(Locale.ROOT);
    }
}
