package com.sevadesk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Priest / Pujari services: staff list services and priests with their hours; a website visitor books a free time
 * without an account; staff confirm (re-pricing it); the visitor pays on Stripe, which finalizes the booking.
 */
class PriestServiceTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TenantRepository tenants;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired ApplicationEventPublisher events;
    @MockitoBean Mailer mailer;
    @MockitoBean OrderCheckout checkout;

    String admin;

    @BeforeEach
    void setUp() throws Exception {
        clearInvocations(mailer);
        when(mailer.enabled()).thenReturn(true);
        when(mailer.send(anyString(), anyString(), anyString())).thenReturn(true);
        when(checkout.enabled()).thenReturn(true);
        admin = staff("seva-admin@test.local", "ADMIN");
    }

    @Test
    void aVisitorBooksAFreeTimeTheTempleConfirmsAndPaymentFinalizesIt() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        LocalDate saturday = LocalDate.now().plusDays(30).with(TemporalAdjusters.next(DayOfWeek.SATURDAY));

        String service = call(post("/api/seva/services"), admin, """
                {"name":"Satyanarayan Puja %s","description":"With katha and prasadam","durationMinutes":120,
                 "price":151,"place":"EITHER","active":true}""".formatted(tag), 201).get("id").asText();
        String priestEmail = "priest-" + tag + "@example.com";
        String priest = call(post("/api/seva/priests"), admin, """
                {"name":"Pandit Ram %s","email":"%s","languages":"Hindi, English","serviceIds":["%s"],
                 "hours":[{"weekday":6,"starts":"09:00","ends":"13:00"}],
                 "timeOff":[{"from":"%s","to":"%s","note":"Travelling"}]}"""
                .formatted(tag, priestEmail, service, saturday.plusWeeks(1), saturday.plusWeeks(1)), 201).get("id").asText();
        call(post("/api/seva/services"), admin, "{\"name\":\"\",\"price\":10}", 400);
        call(post("/api/seva/priests"), admin, """
                {"name":"Bad hours","hours":[{"weekday":6,"starts":"13:00","ends":"09:00"}]}""", 400);

        // the public list shows the service, the priest and their weekly hours
        String list = page(get("/priest-services")).getContentAsString();
        assertThat(list).contains("Satyanarayan Puja " + tag).contains("$151.00").contains("2 hours")
                .contains("Pandit Ram " + tag).contains("Sat: 9:00 AM – 1:00 PM").contains("Speaks Hindi, English");

        // 9:00 to 13:00 fits a two-hour service at 9:00, 9:30, 10:00, 10:30 and 11:00; none while on a day off
        String day = page(get("/priest-services/" + service + "/book").param("date", saturday.toString())).getContentAsString();
        assertThat(Pattern.compile("name=\"starts\"").matcher(day).results().count()).isEqualTo(5);
        assertThat(day).contains("value=\"11:00\"").doesNotContain("value=\"11:30\"");
        assertThat(page(get("/priest-services/" + service + "/book").param("date", saturday.plusWeeks(1).toString()))
                .getContentAsString()).contains("No priest is free");

        // a home booking needs the address; then the request holds the time
        String email = "visitor-" + tag + "@example.com";
        var missing = page(post("/priest-services/" + service + "/book").param("date", saturday.toString()).param("starts", "10:00")
                .param("place", "HOME").param("name", "Lakshmi Devi").param("email", email).param("phone", "732 555 0100"));
        assertThat(missing.getStatus()).isEqualTo(422);
        assertThat(missing.getContentAsString()).contains("give the address");
        var done = page(post("/priest-services/" + service + "/book").param("date", saturday.toString()).param("starts", "10:00")
                .param("place", "HOME").param("address", "12 Main St, Somerset, NJ").param("name", "Lakshmi Devi")
                .param("email", email).param("phone", "732 555 0100").param("gotra", "Kashyapa"));
        assertThat(done.getStatus()).isEqualTo(302);
        String link = done.getRedirectedUrl();
        assertThat(link).startsWith("/priest-services/booking/");
        Matcher m = Pattern.compile("/priest-services/booking/([0-9a-f-]+)\\?key=([A-Za-z0-9_-]+)").matcher(link);
        assertThat(m.find()).isTrue();
        String id = m.group(1), key = m.group(2);
        assertThat(page(get(link)).getContentAsString()).contains("Waiting for the temple").contains("12 Main St");
        verify(mailer).send(eq(email), contains("Request received"), contains("The temple will confirm it"));
        assertThat(page(get("/priest-services/booking/" + id).param("key", "wrong")).getStatus()).isEqualTo(404);

        // 10:00–12:00 is now held: 9:00, 9:30, 10:00, 10:30, 11:00 overlap; nothing else fits before 13:00
        assertThat(page(get("/priest-services/" + service + "/book").param("date", saturday.toString())).getContentAsString())
                .contains("No priest is free");
        var taken = page(post("/priest-services/" + service + "/book").param("date", saturday.toString()).param("starts", "10:30")
                .param("place", "TEMPLE").param("name", "Second Visitor").param("email", "second-" + tag + "@example.com")
                .param("phone", "732 555 0101"));
        assertThat(taken.getContentAsString()).contains("no longer free");

        // not payable until confirmed
        assertThat(page(post("/priest-services/booking/" + id + "/pay").param("key", key)).getRedirectedUrl()).contains("error=");

        // staff confirm with a new price (travel for a home puja): the visitor gets the pay link
        JsonNode requests = call(get("/api/seva/bookings").param("status", "REQUESTED"), admin, null, 200);
        assertThat(requests.toString()).contains(id).contains("Pandit Ram " + tag);
        JsonNode approved = call(post("/api/seva/bookings/" + id + "/approve"), admin,
                "{\"amount\":201,\"note\":\"Includes travel\"}", 200);
        assertThat(approved.get("status").asText()).isEqualTo("APPROVED");
        assertThat(approved.get("amount").decimalValue()).isEqualByComparingTo("201");
        var text = ArgumentCaptor.forClass(String.class);
        verify(mailer).send(eq(email), contains("Confirmed: please pay"), text.capture());
        assertThat(text.getValue()).contains("$201.00").contains("/priest-services/booking/" + id + "?key=" + key)
                .contains("Includes travel");

        // paying: Stripe, then the webhook finalizes it once; the visitor, priest and temple are told
        when(checkout.start(any())).thenReturn(new OrderCheckout.Started("cs_" + tag, "https://stripe.test/pay"));
        assertThat(page(get(link)).getContentAsString()).contains("Pay $201.00 by card");
        assertThat(page(post("/priest-services/booking/" + id + "/pay").param("key", key)).getRedirectedUrl())
                .isEqualTo("https://stripe.test/pay");
        TenantContext.runAs(somerset(), () -> {
            events.publishEvent(new CheckoutPaid("priest", id, "cs_" + tag, "pi_" + tag, new BigDecimal("201"), Instant.now()));
            events.publishEvent(new CheckoutPaid("priest", id, "cs_" + tag, "pi_" + tag, new BigDecimal("201"), Instant.now()));
        });
        verify(mailer, times(1)).send(eq(email), contains("Booking confirmed"), contains("payment of $201.00 was received"));
        verify(mailer, times(1)).send(eq(priestEmail), contains("New booking"), contains("Gotra: Kashyapa"));
        assertThat(page(get(link)).getContentAsString()).contains("Booked and paid");
        assertThat(call(get("/api/seva/bookings").param("status", "PAID"), admin, null, 200).toString()).contains(id);

        // cancelling with a refund goes back through Stripe
        when(checkout.refund("pi_" + tag, new BigDecimal("101"))).thenReturn("re_" + tag);
        JsonNode cancelled = call(post("/api/seva/bookings/" + id + "/cancel"), admin,
                "{\"reason\":\"Priest unwell\",\"refund\":101}", 200);
        assertThat(cancelled.get("status").asText()).isEqualTo("CANCELLED");
        verify(checkout).refund("pi_" + tag, new BigDecimal("101"));
        verify(mailer).send(eq(email), contains("Booking cancelled"), contains("refund of $101.00"));

        // a priest with bookings can't be deleted; one without can
        call(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/seva/priests/" + priest), admin, null, 400);
    }

    @Test
    void declinedRequestsFreeTheTimeAndOnlyStaffManagePriestServices() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        LocalDate monday = LocalDate.now().plusDays(45).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        String service = call(post("/api/seva/services"), admin, """
                {"name":"Archana %s","durationMinutes":30,"price":0,"place":"TEMPLE"}""".formatted(tag), 201).get("id").asText();
        call(post("/api/seva/priests"), admin, """
                {"name":"Pujari %s","serviceIds":["%s"],"hours":[{"weekday":1,"starts":"18:00","ends":"18:30"}]}"""
                .formatted(tag, service), 201);

        var done = page(post("/priest-services/" + service + "/book").param("date", monday.toString()).param("starts", "18:00")
                .param("name", "Visitor " + tag).param("email", "archana-" + tag + "@example.com").param("phone", "732 555 0102"));
        String id = done.getRedirectedUrl().replaceAll(".*/booking/([0-9a-f-]+)\\?.*", "$1");
        assertThat(page(get("/priest-services/" + service + "/book").param("date", monday.toString())).getContentAsString())
                .contains("No priest is free");
        call(post("/api/seva/bookings/" + id + "/decline"), admin, "{\"reason\":\"Temple closed that evening\"}", 200);
        verify(mailer).send(eq("archana-" + tag + "@example.com"), contains("Your request"), contains("Temple closed"));
        assertThat(page(get("/priest-services/" + service + "/book").param("date", monday.toString())).getContentAsString())
                .contains("value=\"18:00\"");

        // a free service is final as soon as it is confirmed: no payment step
        done = page(post("/priest-services/" + service + "/book").param("date", monday.toString()).param("starts", "18:00")
                .param("name", "Visitor " + tag).param("email", "archana-" + tag + "@example.com").param("phone", "732 555 0102"));
        String again = done.getRedirectedUrl().replaceAll(".*/booking/([0-9a-f-]+)\\?.*", "$1");
        assertThat(call(post("/api/seva/bookings/" + again + "/approve"), admin, "{}", 200).get("status").asText()).isEqualTo("PAID");
        verify(mailer, atLeastOnce()).send(eq("archana-" + tag + "@example.com"), contains("Booking confirmed"), contains("nothing to pay"));

        // the priest role manages it; front desk can't
        String priestUser = staff("seva-priest@test.local", "PRIEST");
        call(get("/api/seva"), priestUser, null, 200);
        String desk = staff("seva-desk@test.local", "FRONT_DESK");
        call(get("/api/seva"), desk, null, 403);
        call(post("/api/seva/services"), desk, "{\"name\":\"x\",\"price\":1}", 403);
    }

    private String staff(String email, String role) throws Exception {
        TenantContext.runAs(somerset(), () -> {
            if (users.findByEmailIgnoreCase(email).isEmpty()) {
                users.save(new AppUser(email, encoder.encode("seva-password-1"), "Tester", List.of(role)));
            }
        });
        var res = mvc.perform(post("/api/auth/login").with(host(SITE)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"seva-password-1\"}".formatted(email))).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(200);
        String c = res.getHeader(HttpHeaders.SET_COOKIE);
        return c.substring(c.indexOf('=') + 1, c.indexOf(';'));
    }

    private MockHttpServletResponse page(MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.with(host(SITE))).andReturn().getResponse();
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
