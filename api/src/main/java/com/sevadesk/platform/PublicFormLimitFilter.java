package com.sevadesk.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Set;

/**
 * Limits how many public forms one internet address may send in an hour (see {@link RateLimits}): every website form
 * (bookings, registration, donations, subscribe, shop sign-in and checkout) and the app's sign-up and "forgot password".
 * The gift-shop cart buttons and the Stripe webhook are not counted.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)   // after the forwarded-header filter, so the address is the visitor's
class PublicFormLimitFilter extends OncePerRequestFilter {

    private static final Set<String> APP_FORMS = Set.of("/api/auth/signup", "/api/auth/forgot-password",
            "/api/public/chat/visitor");

    private final RateLimits limits;

    PublicFormLimitFilter(RateLimits limits) {
        this.limits = limits;
    }

    static boolean counted(String method, String path) {
        if (!"POST".equals(method)) return false;
        if (APP_FORMS.contains(path)) return true;
        return !path.startsWith("/api/") && !path.startsWith("/gift-shop/cart/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (counted(request.getMethod(), request.getRequestURI())) {
            try {
                limits.publicForm(request.getRemoteAddr());
            } catch (ResponseStatusException e) {
                response.setStatus(429);
                response.setHeader("Retry-After", "3600");
                boolean api = request.getRequestURI().startsWith("/api/");
                response.setContentType(api ? "application/problem+json" : "text/html;charset=UTF-8");
                response.getWriter().write(api
                        ? "{\"status\":429,\"detail\":\"" + RateLimits.TOO_MANY + "\"}"
                        : "<!DOCTYPE html><meta charset=utf-8><title>Please wait</title>"
                          + "<p style=\"font-family:sans-serif;max-width:32rem;margin:3rem auto\">"
                          + "We've received many forms from your connection in the last hour. Please wait a while and "
                          + "try again, or call the temple.</p>");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
