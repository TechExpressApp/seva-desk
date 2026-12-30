package com.sevadesk.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Content-Security-Policy for the public website: the browser runs only the site's own script files and the few
 * inline scripts that carry this request's nonce ({@code th:attr="nonce=${cspNonce}"}), so even text that slipped
 * past cleaning can't run code. Pictures may come from any https address; videos only from YouTube; forms may only
 * go to this site and Stripe Checkout. The API (JSON) and the app (served by Caddy) are not covered here.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
class ContentSecurityPolicyFilter extends OncePerRequestFilter {

    static final String NONCE = "cspNonce";
    private static final SecureRandom RANDOM = new SecureRandom();

    static String policy(String nonce) {
        return "default-src 'self'; "
                + "script-src 'self' 'nonce-" + nonce + "'; "
                + "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; "
                + "font-src 'self' https://fonts.gstatic.com; "
                + "img-src 'self' data: https:; "
                + "frame-src https://www.youtube-nocookie.com https://www.youtube.com; "
                + "connect-src 'self'; "
                + "form-action 'self' https://checkout.stripe.com; "
                + "base-uri 'self'; object-src 'none'; frame-ancestors 'none'";
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/api/") || path.startsWith("/actuator/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        String nonce = Base64.getEncoder().encodeToString(bytes);
        request.setAttribute(NONCE, nonce);
        response.setHeader("Content-Security-Policy", policy(nonce));
        chain.doFilter(request, response);
    }
}
