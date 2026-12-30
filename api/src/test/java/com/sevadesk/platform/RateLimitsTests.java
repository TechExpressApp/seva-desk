package com.sevadesk.platform;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatNoException;

class RateLimitsTests {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-30T10:00:00Z"));
    private final Clock clock = new Clock() {
        public ZoneOffset getZone() { return ZoneOffset.UTC; }
        public Clock withZone(java.time.ZoneId zone) { return this; }
        public Instant instant() { return now.get(); }
    };

    @Test
    void oneAddressTryingManyAccountsIsStopped() {
        var limits = new RateLimits(5, 3, 30, clock);
        limits.loginFailed("a@x.org", "1.2.3.4");
        limits.loginFailed("b@x.org", "1.2.3.4");
        limits.loginFailed("c@x.org", "1.2.3.4");
        assertThatThrownBy(() -> limits.checkLogin("d@x.org", "1.2.3.4")).isInstanceOf(ResponseStatusException.class);
        assertThatNoException().isThrownBy(() -> limits.checkLogin("d@x.org", "5.6.7.8"));
        now.set(now.get().plus(Duration.ofMinutes(16)));                 // the 15 minutes are up
        assertThatNoException().isThrownBy(() -> limits.checkLogin("d@x.org", "1.2.3.4"));
    }

    @Test
    void aGoodSignInClearsTheAccountsCount() {
        var limits = new RateLimits(2, 100, 30, clock);
        limits.loginFailed("a@x.org", "1.1.1.1");
        limits.loginSucceeded("A@x.org ");
        limits.loginFailed("a@x.org", "1.1.1.1");
        assertThatNoException().isThrownBy(() -> limits.checkLogin("a@x.org", "1.1.1.1"));
    }

    @Test
    void publicFormsArePerAddressPerHour() {
        var limits = new RateLimits(5, 30, 2, clock);
        limits.publicForm("9.9.9.9");
        limits.publicForm("9.9.9.9");
        assertThatThrownBy(() -> limits.publicForm("9.9.9.9")).isInstanceOf(ResponseStatusException.class);
        limits.publicForm("8.8.8.8");
        now.set(now.get().plus(Duration.ofMinutes(61)));
        limits.publicForm("9.9.9.9");
    }

    @Test
    void whichRequestsCountAsPublicForms() {
        assertThat(PublicFormLimitFilter.counted("POST", "/guest-house/1/book")).isTrue();
        assertThat(PublicFormLimitFilter.counted("POST", "/donate/checkout")).isTrue();
        assertThat(PublicFormLimitFilter.counted("POST", "/api/auth/signup")).isTrue();
        assertThat(PublicFormLimitFilter.counted("POST", "/api/auth/forgot-password")).isTrue();
        assertThat(PublicFormLimitFilter.counted("POST", "/api/public/stripe/webhook")).isFalse();
        assertThat(PublicFormLimitFilter.counted("POST", "/api/donations")).isFalse();
        assertThat(PublicFormLimitFilter.counted("POST", "/gift-shop/cart/add")).isFalse();
        assertThat(PublicFormLimitFilter.counted("GET", "/donate")).isFalse();
    }

    @Test
    void safeHtmlKeepsFormattingAndDropsCode() {
        String out = SafeHtml.clean("<h2>Title</h2><p style=\"x\" onclick=\"y()\">Hi <a href=\"https://iskcon.org\">link</a></p>"
                + "<iframe src=\"https://evil\"></iframe><svg onload=alert(1)>");
        assertThat(out).contains("<h2>Title</h2>").contains("<a href=\"https://iskcon.org\">link</a>")
                .doesNotContain("onclick").doesNotContain("iframe").doesNotContain("svg").doesNotContain("style");
    }
}
