package com.sevadesk.platform;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import jakarta.servlet.http.HttpServletRequest;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Sign-in for staff and app users (devotees), app sign-up with email confirmation, and deleting your own app account.
 * Sign-in Issues a tenant-bound JWT in an httpOnly cookie, carrying the user's token version so that
 * deactivation, role changes and password changes end existing sessions (see SessionGuardFilter).
 * Wrong passwords are limited per account and per internet address (see RateLimits).
 * TODO: TOTP second factor for ADMIN/TREASURER.
 */
@RestController
@RequestMapping("/api/auth")
class AuthController {

    record LoginRequest(@NotBlank String email, @NotBlank String password) {}
    record ChangePasswordRequest(@NotBlank String currentPassword, @NotBlank String newPassword) {}
    record ForgotRequest(String email) {}
    record ResetRequest(@NotBlank String token, @NotBlank String newPassword) {}
    record SignUpRequest(String firstName, String lastName, String email, String password) {}
    record VerifyRequest(@NotBlank String token, String password) {}
    record DeleteRequest(@NotBlank String password) {}

    /**
     * The signed-in user, with the admin-app modules their roles open. staff: has at least one role, so the app shows
     * the admin screens as well as the devotee ones.
     */
    record Me(String email, String displayName, List<String> roles, Set<String> modules, boolean mustChangePassword,
              boolean staff) {
        static Me of(AppUser u) {
            Set<String> modules = new LinkedHashSet<>();
            u.getRoles().stream().filter(Role::isValid).map(Role::valueOf).forEach(r -> modules.addAll(r.modules()));
            return new Me(u.getEmail(), u.getDisplayName(), u.getRoles(), modules, u.isMustChangePassword(), u.isStaff());
        }
    }

    static final String CONFIRM_EMAIL = "Please confirm your email address first. We've sent you a link; "
            + "check your inbox (and spam folder).";

    private static final String WRONG_LOGIN = "Email or password is incorrect";

    private final AppUserRepository users;
    private final TenantRepository tenants;
    private final Passwords passwords;
    private final RateLimits limits;
    private final JwtEncoder jwtEncoder;
    private final Duration ttl;
    private final Duration appTtl;
    private final boolean secureCookie;

    AuthController(AppUserRepository users, TenantRepository tenants, Passwords passwords, RateLimits limits, JwtEncoder jwtEncoder,
                   @Value("${sevadesk.jwt.ttl}") Duration ttl,
                   @Value("${sevadesk.jwt.app-ttl:60d}") Duration appTtl,
                   @Value("${sevadesk.cookie.secure}") boolean secureCookie) {
        this.users = users;
        this.tenants = tenants;
        this.passwords = passwords;
        this.limits = limits;
        this.jwtEncoder = jwtEncoder;
        this.ttl = ttl;
        this.appTtl = appTtl;
        this.secureCookie = secureCookie;
    }

    @PostMapping("/login")
    @Transactional
    ResponseEntity<Me> login(@Valid @RequestBody LoginRequest req, HttpServletRequest http) {
        String email = req.email().strip();
        String address = http.getRemoteAddr();
        limits.checkLogin(email, address);
        AppUser found = users.findByEmailIgnoreCase(email).orElse(null);
        boolean ok;
        if (found == null) {
            passwords.matchNothing(req.password());
            ok = false;
        } else {
            ok = passwords.matches(req.password(), found.getPasswordHash()) && found.isActive();
        }
        if (!ok) {
            limits.loginFailed(email, address);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, WRONG_LOGIN);
        }
        limits.loginSucceeded(email);
        AppUser user = found;
        if (!user.isEmailVerified()) {                       // only said after a correct password
            passwords.resendVerification(user, templeName(), baseUrl());
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, CONFIRM_EMAIL);
        }
        user.recordLogin();
        return signedIn(user);
    }

    /** App sign-up. Answers the same whether or not the email already has an account. */
    @PostMapping("/signup")
    ResponseEntity<?> signUp(@RequestBody SignUpRequest req) {
        String problem = passwords.signUp(req.firstName(), req.lastName(), req.email(), req.password(), templeName(), baseUrl());
        if (problem != null) return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, problem));
        return ResponseEntity.accepted().build();
    }

    /**
     * The link in the "confirm your email" message, with the password chosen at sign-up: confirms the address and signs
     * the person in.
     */
    @PostMapping("/verify-email")
    @Transactional(noRollbackFor = Passwords.WrongPassword.class)
    ResponseEntity<?> verifyEmail(@Valid @RequestBody VerifyRequest req) {
        AppUser user;
        try {
            user = passwords.verify(req.token(), req.password()).orElse(null);
        } catch (Passwords.WrongPassword e) {
            return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                    "That isn't the password you chose when you signed up. Try again, or sign up again to choose a new one."));
        }
        if (user == null) {
            return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                    "This link has expired or was already used. Sign in to get a new one."));
        }
        user.recordLogin();
        return signedIn(user);
    }

    /**
     * Deletes your own app account (the app stores require this). Staff logins are managed by an administrator.
     * The temple keeps its records of your donations and registrations; only the login is removed.
     */
    @PostMapping("/delete-account")
    @Transactional
    ResponseEntity<Void> deleteAccount(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody DeleteRequest req) {
        AppUser user = current(jwt);
        if (user.isStaff()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Staff logins are removed by an administrator (Users in the admin).");
        }
        if (!passwords.matches(req.password(), user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Your password is incorrect.");
        }
        passwords.deleteAccount(user);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString()).build();
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout() {
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString()).build();
    }

    @GetMapping("/me")
    Me me(@AuthenticationPrincipal Jwt jwt) {
        return Me.of(current(jwt));
    }

    /** Change your own password (also the way to replace a temporary one). Signs out your other sessions. */
    @PostMapping("/change-password")
    @Transactional
    ResponseEntity<Me> changePassword(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ChangePasswordRequest req) {
        AppUser user = current(jwt);
        if (!passwords.matches(req.currentPassword(), user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Your current password is incorrect.");
        }
        if (req.newPassword().equals(req.currentPassword())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a password different from the current one.");
        }
        String problem = Passwords.problemWith(req.newPassword(), user);
        if (problem != null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, problem);
        user.changePassword(passwords.encode(req.newPassword()), false);
        return signedIn(user);
    }

    /** Always answers the same way, so it never reveals whether an email has an account. */
    @PostMapping("/forgot-password")
    ResponseEntity<Void> forgotPassword(@RequestBody ForgotRequest req) {
        passwords.forgot(req.email(), templeName(), baseUrl());
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/reset-password")
    ResponseEntity<?> resetPassword(@Valid @RequestBody ResetRequest req) {
        String problem = passwords.reset(req.token(), req.newPassword());
        if (problem != null) return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, problem));
        return ResponseEntity.noContent().build();
    }

    private AppUser current(Jwt jwt) {
        return users.findById(UUID.fromString(jwt.getSubject()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please sign in again."));
    }

    /**
     * Issues the sign-in. In a browser: an httpOnly cookie. From the phone apps (they send X-SevaDesk-App): the token
     * in the X-Auth-Token header, valid longer, which the app keeps on the phone and sends as a bearer token.
     */
    private ResponseEntity<Me> signedIn(AppUser user) {
        var tenant = TenantContext.require();
        boolean app = fromApp();
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder()
                .subject(user.getId().toString())
                .issuedAt(now)
                .expiresAt(now.plus(app ? appTtl : ttl))
                .claim("tid", tenant.id().toString())
                .claim("email", user.getEmail())
                .claim("name", user.getDisplayName())
                .claim("roles", user.getRoles())
                .claim("tv", user.getTokenVersion())
                .build();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        if (app) return ResponseEntity.ok().header(SecurityConfig.TOKEN_HEADER, token).body(Me.of(user));
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie(token, ttl).toString())
                .body(Me.of(user));
    }

    private static boolean fromApp() {
        var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        return attrs instanceof org.springframework.web.context.request.ServletRequestAttributes s
                && "1".equals(s.getRequest().getHeader(SecurityConfig.APP_HEADER));
    }

    private String templeName() {
        return tenants.findById(TenantContext.require().id()).map(Tenant::getName).orElse("your temple");
    }

    static String baseUrl() {
        return ServletUriComponentsBuilder.fromCurrentContextPath().toUriString();
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(SecurityConfig.TOKEN_COOKIE, value)
                .httpOnly(true).secure(secureCookie).sameSite("Strict").path("/").maxAge(maxAge).build();
    }
}
