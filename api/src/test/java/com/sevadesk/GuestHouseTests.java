package com.sevadesk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sevadesk.guesthouse.GuestHouse;
import com.sevadesk.payments.CheckoutPaid;
import com.sevadesk.payments.OrderCheckout;
import com.sevadesk.platform.AppUser;
import com.sevadesk.platform.AppUserRepository;
import com.sevadesk.platform.Mailer;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Guest house: request, approval, Stripe payment, reminder, cancel with refund; rooms are never given twice. */
class GuestHouseTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;
    @MockitoBean Mailer mailer;
    @MockitoBean OrderCheckout checkout;
    @Autowired GuestHouse house;
    @Autowired ApplicationEventPublisher events;

    String admin;

    @BeforeEach
    void setUp() throws Exception {
        clearInvocations(mailer);
        when(mailer.enabled()).thenReturn(true);
        when(mailer.send(anyString(), anyString(), anyString())).thenReturn(true);
        TenantContext.runAs(somerset(), () -> {
            if (users.findByEmailIgnoreCase("gh-admin@test.local").isEmpty()) {
                users.save(new AppUser("gh-admin@test.local", encoder.encode("admin-password-1"), "Admin", List.of("ADMIN")));
            }
        });
        admin = login("gh-admin@test.local", "admin-password-1", 200);
    }

    @Test
    void requestApprovePayRemindAndCancelWithRefund() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        LocalDate in = LocalDate.now().plusDays(40), out = in.plusDays(2);
        String room = call(post("/api/guesthouse/rooms"), admin, """
                {"name":"Tulasi %s","description":"Quiet room with two beds","pricePerNight":75,"maxGuests":2,
                 "instructions":"Room 3, upstairs. Key code 1234.","active":true}""".formatted(tag), 201).get("id").asText();
        call(put("/api/guesthouse/settings"), admin, """
                {"instructions":"Parking behind the temple.","checkInTime":"15:00","checkOutTime":"11:00"}""", 200);

        String email = "gh-" + tag + "@example.com";
        String devotee = readyDevotee(email);
        call(get("/api/guesthouse/rooms"), devotee, null, 403);                    // staff only
        assertThat(call(get("/api/me/guesthouse"), devotee, null, 200).get("rooms").toString()).contains("Tulasi " + tag)
                .doesNotContain("Key code");                                           // instructions only once confirmed

        call(post("/api/me/guesthouse/bookings"), devotee, request(room, in, out, 3), 400);   // too many guests
        JsonNode b = call(post("/api/me/guesthouse/bookings"), devotee, request(room, in, out, 2), 201);
        String id = b.get("id").asText();
        assertThat(b.get("status").asText()).isEqualTo("REQUESTED");
        assertThat(b.get("amount").decimalValue()).isEqualByComparingTo("150");
        verify(mailer).send(eq(email), contains("request received"), contains("Tulasi " + tag));

        // the nights are held: an overlapping request is refused, the next night is fine
        String other = readyDevotee("gh2-" + tag + "@example.com");
        JsonNode taken = call(post("/api/me/guesthouse/bookings"), other, request(room, in.plusDays(1), out.plusDays(1), 1), 400);
        assertThat(taken.get("detail").asText()).contains("already taken");
        String next = call(post("/api/me/guesthouse/bookings"), other, request(room, out, out.plusDays(1), 1), 201).get("id").asText();
        JsonNode avail = call(get("/api/me/guesthouse/availability?from=" + in + "&to=" + out.plusDays(3)), devotee, null, 200);
        assertThat(avail.get("taken").get(room).size()).isEqualTo(3);

        call(post("/api/me/guesthouse/bookings/" + id + "/pay"), devotee, null, 400);   // not approved yet
        call(post("/api/guesthouse/bookings/" + id + "/approve"), admin, "{\"note\":\"Welcome!\"}", 200);
        verify(mailer).send(eq(email), contains("Approved"), contains("/app/guesthouse"));

        when(checkout.start(any())).thenReturn(new OrderCheckout.Started("cs_test_" + tag, "https://stripe.test/pay"));
        assertThat(call(post("/api/me/guesthouse/bookings/" + id + "/pay"), devotee, null, 200).get("url").asText())
                .isEqualTo("https://stripe.test/pay");

        // Stripe's webhook: paid -> confirmed, with the instructions; a repeat delivery does nothing more
        TenantContext.runAs(somerset(), () -> {
            events.publishEvent(new CheckoutPaid("guesthouse", id, "cs_test_" + tag, "pi_" + tag, new BigDecimal("150"), Instant.now()));
            events.publishEvent(new CheckoutPaid("guesthouse", id, "cs_test_" + tag, "pi_" + tag, new BigDecimal("150"), Instant.now()));
        });
        verify(mailer, org.mockito.Mockito.times(1)).send(eq(email), contains("Booking confirmed"), contains("Key code 1234"));
        assertThat(call(get("/api/me/guesthouse/bookings"), devotee, null, 200).get(0).get("status").asText()).isEqualTo("CONFIRMED");

        // the reminder the day before, once
        int[] sent = new int[2];
        TenantContext.runAs(somerset(), () -> { sent[0] = house.sendReminders(in.minusDays(1)); sent[1] = house.sendReminders(in.minusDays(1)); });
        assertThat(sent[0]).isGreaterThanOrEqualTo(1);
        assertThat(sent[1]).isZero();
        verify(mailer).send(eq(email), contains("See you tomorrow"), contains("Parking behind the temple."));

        // cancel with a partial refund on Stripe
        call(post("/api/guesthouse/bookings/" + id + "/cancel"), admin, "{\"reason\":\"Plans changed\",\"refund\":200}", 400);  // more than paid
        when(checkout.refund("pi_" + tag, new BigDecimal("50"))).thenReturn("re_" + tag);
        JsonNode cancelled = call(post("/api/guesthouse/bookings/" + id + "/cancel"), admin, "{\"reason\":\"Plans changed\",\"refund\":50}", 200);
        assertThat(cancelled.get("status").asText()).isEqualTo("CANCELLED");
        assertThat(cancelled.get("refunded").decimalValue()).isEqualByComparingTo("50");
        verify(checkout).refund("pi_" + tag, new BigDecimal("50"));
        verify(mailer).send(eq(email), contains("Booking cancelled"), contains("refund of $50.00"));

        // the other request is rejected; its nights are free again
        call(post("/api/guesthouse/bookings/" + next + "/reject"), admin, "{\"note\":\"Closed for repairs\"}", 200);
        avail = call(get("/api/me/guesthouse/availability?from=" + in + "&to=" + out.plusDays(3)), devotee, null, 200);
        assertThat(avail.get("taken").get(room).size()).isZero();
    }

    @Test
    void aWebsiteVisitorRequestsWithoutAnAccountAndPaysFromTheirOwnLink() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        LocalDate in = LocalDate.now().plusDays(3), out = in.plusDays(2);
        String room = call(post("/api/guesthouse/rooms"), admin, """
                {"name":"Govardhan %s","description":"Garden view","pricePerNight":60,"maxGuests":3,
                 "instructions":"Door code 9876.","active":true}""".formatted(tag), 201).get("id").asText();

        String list = page(get("/guest-house")).getContentAsString();
        assertThat(list).contains("Govardhan " + tag).contains("/guest-house/" + room + "/book").doesNotContain("Door code");
        String form = page(get("/guest-house/" + room + "/book").param("checkIn", in.toString()).param("checkOut", out.toString()))
                .getContentAsString();
        assertThat(form).contains("2 nights: $120.00 in total").contains("class=\"free\"").doesNotContain("Door code");

        // a missing phone is refused, with the answers kept
        var refused = page(post("/guest-house/" + room + "/book").param("checkIn", in.toString()).param("checkOut", out.toString())
                .param("guests", "2").param("name", "Radha Visitor " + tag).param("email", "visit-" + tag + "@example.com"));
        assertThat(refused.getStatus()).isEqualTo(422);
        assertThat(refused.getContentAsString()).contains("phone number").contains("Radha Visitor " + tag);

        String email = "visit-" + tag + "@example.com";
        var made = page(post("/guest-house/" + room + "/book").param("checkIn", in.toString()).param("checkOut", out.toString())
                .param("guests", "2").param("name", "Radha Visitor " + tag).param("email", email)
                .param("phone", "+1 732 555 0199").param("note", "Late arrival"));
        assertThat(made.getStatus()).isEqualTo(302);
        var link = Pattern.compile("/guest-house/booking/([0-9a-f-]{36})\\?key=([A-Za-z0-9_-]+)&new=1").matcher(made.getRedirectedUrl());
        assertThat(link.find()).as(made.getRedirectedUrl()).isTrue();
        String id = link.group(1), key = link.group(2);
        verify(mailer).send(eq(email), contains("request received"), contains("/guest-house/booking/" + id + "?key=" + key));

        // the page needs the right key; the nights are now taken
        assertThat(page(get("/guest-house/booking/" + id).param("key", "wrong")).getStatus()).isEqualTo(404);
        assertThat(page(get("/guest-house/booking/" + id).param("key", key)).getContentAsString())
                .contains("Waiting for the temple").contains("$120.00");
        assertThat(page(get("/guest-house/" + room + "/book")).getContentAsString()).contains("class=\"taken\"");
        var clash = page(post("/guest-house/" + room + "/book").param("checkIn", in.plusDays(1).toString())
                .param("checkOut", out.plusDays(1).toString()).param("guests", "1").param("name", "Other " + tag)
                .param("email", "other-" + tag + "@example.com").param("phone", "+1 732 555 0198"));
        assertThat(clash.getContentAsString()).contains("already taken");

        // staff see it with the other requests, approve it: the email links back to the visitor's page
        assertThat(call(get("/api/guesthouse/bookings?status=REQUESTED&from=" + in + "&to=" + out), admin, null, 200).toString()).contains("Radha Visitor " + tag);
        page(post("/guest-house/booking/" + id + "/pay").param("key", key));          // not approved yet: back to the page
        org.mockito.Mockito.verify(checkout, never()).start(any());
        call(post("/api/guesthouse/bookings/" + id + "/approve"), admin, "{}", 200);
        verify(mailer).send(eq(email), contains("Approved"), contains("/guest-house/booking/" + id + "?key=" + key));

        when(checkout.start(any())).thenReturn(new OrderCheckout.Started("cs_v_" + tag, "https://stripe.test/visitor"));
        assertThat(page(post("/guest-house/booking/" + id + "/pay").param("key", "wrong")).getRedirectedUrl()).contains("error=");
        assertThat(page(post("/guest-house/booking/" + id + "/pay").param("key", key)).getRedirectedUrl()).isEqualTo("https://stripe.test/visitor");
        TenantContext.runAs(somerset(), () ->
                events.publishEvent(new CheckoutPaid("guesthouse", id, "cs_v_" + tag, "pi_v_" + tag, new BigDecimal("120"), Instant.now())));
        verify(mailer).send(eq(email), contains("Booking confirmed"), contains("Door code 9876."));
        assertThat(page(get("/guest-house/booking/" + id).param("key", key)).getContentAsString()).contains("Confirmed and paid");
    }

    private org.springframework.mock.web.MockHttpServletResponse page(MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.with(host(SITE))).andReturn().getResponse();
    }

    private static String request(String room, LocalDate in, LocalDate out, int guests) {
        return """
                {"roomId":"%s","checkIn":"%s","checkOut":"%s","guests":%d,"phone":"+1 732 555 0100","note":"Arriving by car"}"""
                .formatted(room, in, out, guests);
    }

    private String readyDevotee(String email) throws Exception {
        call(post("/api/auth/signup"), null, signUp("Guest", "Devotee", email, "gita-108!"), 202);
        call(post("/api/auth/verify-email"), null, "{\"token\":\"%s\",\"password\":\"gita-108!\"}".formatted(lastLink(email, "/app/verify-email")), 200);
        return login(email, "gita-108!", 200);
    }

    private String lastLink(String email, String path) {
        var body = ArgumentCaptor.forClass(String.class);
        verify(mailer, atLeastOnce()).send(eq(email), anyString(), body.capture());
        var m = Pattern.compile(Pattern.quote(path) + "\\?token=([A-Za-z0-9_-]+)").matcher(body.getValue());
        assertThat(m.find()).as(body.getValue()).isTrue();
        return m.group(1);
    }

    private static String signUp(String first, String last, String email, String password) {
        return "{\"firstName\":\"%s\",\"lastName\":\"%s\",\"email\":\"%s\",\"password\":\"%s\"}".formatted(first, last, email, password);
    }

    private String unique(String who) {
        return who + "-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
    }

    private String login(String email, String password, int expected) throws Exception {
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password))).andReturn().getResponse();
        assertThat(res.getStatus()).as("login " + email + " " + res.getContentAsString()).isEqualTo(expected);
        if (expected != 200) return null;
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        return c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }

    private JsonNode call(MockHttpServletRequestBuilder req, String token, String body, int expectedStatus) throws Exception {
        req.with(host(SITE));
        if (token != null) req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (body != null) req.contentType(MediaType.APPLICATION_JSON).content(body);
        var res = mvc.perform(req).andReturn().getResponse();
        assertThat(res.getStatus()).as(req + " → " + res.getContentAsString()).isEqualTo(expectedStatus);
        String text = res.getContentAsString();
        return text.isBlank() ? json.nullNode() : json.readTree(text);
    }

    private TenantContext.TenantRef somerset() {
        return tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow().toRef();
    }
}
