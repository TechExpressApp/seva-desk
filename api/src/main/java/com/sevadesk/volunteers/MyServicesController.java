package com.sevadesk.volunteers;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.UUID;

/** "My services" in the app: the signed-in devotee's services, and services open to anyone that they can join. */
@RestController
@RequestMapping("/api/me/services")
class MyServicesController {

    private final VolunteerServices services;

    MyServicesController(VolunteerServices services) {
        this.services = services;
    }

    @GetMapping
    VolunteerServices.Mine mine(@AuthenticationPrincipal Jwt jwt) {
        return services.mine(email(jwt));
    }

    @PostMapping("/{id}/signup")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void signUp(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        services.signUp(email(jwt), id);
    }

    @DeleteMapping("/{id}/signup")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void withdraw(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        services.withdraw(email(jwt), id);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    private static String email(Jwt jwt) {
        String email = jwt == null ? null : jwt.getClaimAsString("email");
        if (email == null || email.isBlank()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please sign in again.");
        return email.strip().toLowerCase(Locale.ROOT);
    }
}
