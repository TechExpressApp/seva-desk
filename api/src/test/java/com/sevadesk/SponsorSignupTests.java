package com.sevadesk;

import com.sevadesk.contacts.ContactRepository;
import com.sevadesk.donors.Donation;
import com.sevadesk.donors.DonationRepository;
import com.sevadesk.events.EventRegistration;
import com.sevadesk.events.EventRegistrationRepository;
import com.sevadesk.payments.CheckoutPaid;
import com.sevadesk.payments.OrderCheckout;
import com.sevadesk.platform.Mailer;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The Gita Jayanti Yajna page: register to attend, or sponsor chapters and pay by card or Zelle. */
class SponsorSignupTests extends PostgresTestBase {

    static final String SITE = "www.iskconsomerset.org";
    static final String PAGE = "gita-jayanti-yajna";
    static final String EVENT = "Gita Jayanti Maha Yajna 2026";

    @Autowired MockMvc mvc;
    @Autowired TenantRepository tenants;
    @Autowired EventRegistrationRepository registrations;
    @Autowired ContactRepository contacts;
    @Autowired DonationRepository donations;
    @Autowired ApplicationEventPublisher events;
    @MockitoBean Mailer mailer;
    @MockitoBean OrderCheckout checkout;

    @BeforeEach
    void setUp() {
        clearInvocations(mailer, checkout);
        when(mailer.send(anyString(), anyString(), anyString())).thenReturn(true);
        when(checkout.enabled()).thenReturn(true);
        when(checkout.start(any())).thenReturn(new OrderCheckout.Started("cs_test_" + UUID.randomUUID(), "https://checkout.stripe.test/pay"));
    }

    @Test
    void thePageShowsTheDetailsAndTheFormAndIsInTheMenu() throws Exception {
        mvc.perform(get("/" + PAGE).with(host(SITE)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Gita Jayanti Maha Yajna 2026")))
                .andExpect(content().string(containsString("Sunday December 20th, 5 pm onwards")))   // flyer's alt text
                .andExpect(content().string(containsString("<h1 class=\"sr-only\">Gita Jayanti Maha Yajna 2026</h1>")))
                .andExpect(content().string(containsString("page-gita-jayanti-yajna")))
                // the flyer on top, and as the picture when the link is shared
                .andExpect(content().string(containsString("<img class=\"page-image\" src=\"/site/gita-jayanti-yajna-flyer.jpg\"")))
                .andExpect(content().string(containsString("<meta property=\"og:image\" content=\"http://www.iskconsomerset.org/site/gita-jayanti-yajna-flyer.jpg\">")))
                .andExpect(content().string(containsString("action=\"/sponsor-signup#signup\"")))
                .andExpect(content().string(containsString("Conclusion – The Perfection of Renunciation")))
                .andExpect(content().string(containsString("name=\"chapter\" value=\"18\"")))
                // open to anyone with the link, but kept out of search engines
                .andExpect(header().string("X-Robots-Tag", "noindex, nofollow"))
                .andExpect(content().string(containsString("<meta name=\"robots\" content=\"noindex, nofollow\">")));
        mvc.perform(get("/sitemap.xml").with(host(SITE)))
                .andExpect(content().string(not(containsString(PAGE))))
                .andExpect(content().string(containsString("/bhagavad-gita-course")));
        mvc.perform(get("/bhagavad-gita-course").with(host(SITE)))
                .andExpect(content().string(not(containsString("name=\"robots\""))));
        mvc.perform(get("/").with(host(SITE)))
                .andExpect(content().string(containsString("Gita Jayanti Yajna")))
                .andExpect(content().string(containsString("href=\"/" + PAGE + "\"")));
    }

    @Test
    void attendingSavesTheRegistrationWithTheFamilySize() throws Exception {
        String email = "yajna-" + tag() + "@example.com";
        String url = mvc.perform(form("Madhava", email).param("participation", "Attend").param("adults", "2").param("children", "1"))
                .andExpect(redirectedUrlPattern("/sponsor-signup/thanks?page=" + PAGE + "&r=*"))
                .andReturn().getResponse().getRedirectedUrl();
        mvc.perform(get(url).with(host(SITE)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Thank you, Madhava!")))
                .andExpect(content().string(containsString("We look forward to welcoming you")));

        var r = registrationFor(email);
        assertThat(r.getEventName()).isEqualTo(EVENT);
        assertThat(r.getAge()).isNull();
        assertThat(r.getDetails()).containsEntry("participation", "Attend").containsEntry("adults", 2)
                .containsEntry("children", 1).doesNotContainKey("chapters");
        verify(checkout, never()).start(any());
    }

    @Test
    void zelleSponsorsSeeHowToPay() throws Exception {
        String email = "yajna-" + tag() + "@example.com";
        String url = mvc.perform(form("Radha", email).param("participation", "Sponsor").param("adults", "1").param("chapter", "7", "3", "99")
                        .param("payment", "Zelle").param("zelleReference", "ZL123"))
                .andReturn().getResponse().getRedirectedUrl();
        assertThat(url).startsWith("/sponsor-signup/thanks?page=" + PAGE);
        mvc.perform(get(url).with(host(SITE)))
                .andExpect(content().string(containsString("donate@iskconsomerset.org")))
                .andExpect(content().string(containsString("$216")))
                .andExpect(content().string(containsString("Chapter 3")))
                .andExpect(content().string(containsString("Knowledge of the Absolute")))
                .andExpect(content().string(containsString("Chapters 3, 7")));

        var r = registrationFor(email);
        assertThat(r.getDetails()).containsEntry("participation", "Sponsor").containsEntry("chapters", List.of(3, 7))
                .containsEntry("amount", "216.00").containsEntry("payment", "Zelle")
                .containsEntry("paymentStatus", "Awaiting Zelle").containsEntry("zelleReference", "ZL123");

        // listed at the bottom of the page straight away, with their chapters (attendees aren't listed)
        mvc.perform(get("/" + PAGE).with(host(SITE)))
                .andExpect(content().string(containsString("Our Yajna sponsors")))
                .andExpect(content().string(containsString("<span class=\"sponsor-name\">Radha " + r.getLastName() + "</span>")))
                .andExpect(content().string(containsString("<span class=\"sponsor-chapters\">Chapters 3, 7</span>")));
        verify(checkout, never()).start(any());
    }

    @Test
    void cardSponsorsPayOnStripeAndThePaymentIsRecorded() throws Exception {
        String email = "yajna-" + tag() + "@example.com";
        mvc.perform(form("Govinda", email).param("participation", "Sponsor").param("adults", "1").param("chapter", "12").param("payment", "Card"))
                .andExpect(redirectedUrl("https://checkout.stripe.test/pay"));
        var payment = ArgumentCaptor.forClass(OrderCheckout.Payment.class);
        verify(checkout).start(payment.capture());
        assertThat(payment.getValue().lines()).extracting(OrderCheckout.Line::name, OrderCheckout.Line::unitPrice)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("Chapter 12 – Devotional Service", new BigDecimal("108")));
        var r = registrationFor(email);
        assertThat(payment.getValue().reference()).isEqualTo(r.getId().toString());
        assertThat(r.getDetails()).containsEntry("paymentStatus", "Awaiting card payment");

        String reference = "pi_test_" + tag();
        for (int i = 0; i < 2; i++) {                // Stripe may deliver twice
            TenantContext.runAs(somerset(), () -> events.publishEvent(new CheckoutPaid("sponsorship", r.getId().toString(),
                    "cs_x", reference, new BigDecimal("108.00"), Instant.now())));
        }
        assertThat(registrationFor(email).getDetails()).containsEntry("paymentStatus", "Paid")
                .containsEntry("paymentReference", reference);
        var recorded = new AtomicReference<Boolean>();
        TenantContext.runAs(somerset(), () ->
                recorded.set(donations.existsByPaymentModeAndReference(Donation.PaymentMode.ONLINE, reference)));
        assertThat(recorded.get()).as("recorded as a donation").isTrue();

        mvc.perform(get("/sponsor-signup/thanks").param("page", PAGE).param("r", r.getId().toString()).with(host(SITE)))
                .andExpect(content().string(containsString("Your card payment has been received")));
    }

    @Test
    void mistakesAreExplainedAndNothingIsSaved() throws Exception {
        String email = "yajna-" + tag() + "@example.com";
        mvc.perform(form("Lalita", email).param("participation", "Sponsor").param("adults", "1").param("payment", "Card"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Please choose at least one chapter to sponsor.")))
                .andExpect(content().string(containsString("value=\"Lalita\"")));
        mvc.perform(form("Lalita", email).param("participation", "Attend").param("adults", "0"))
                .andExpect(content().string(containsString("Please enter the number of adults")));
        var none = new AtomicReference<Boolean>();
        TenantContext.runAs(somerset(), () ->
                none.set(contacts.findFirstByEmailIgnoreCaseOrderByCreatedAtAsc(email).isEmpty()));
        assertThat(none.get()).as("no contact saved").isTrue();

        mvc.perform(get("/sponsor-signup/thanks").param("page", PAGE).param("r", UUID.randomUUID().toString()).with(host(SITE)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/sponsor-signup").with(host(SITE)).param("page", "guru-vandana").param("firstName", "X"))
                .andExpect(status().isNotFound());
    }

    private MockHttpServletRequestBuilder form(String first, String email) {
        return post("/sponsor-signup").with(host(SITE))
                .param("page", PAGE)
                .param("firstName", first).param("lastName", "Das " + tag()).param("email", email)
                .param("phone", "732 555 0199");
    }

    private EventRegistration registrationFor(String email) {
        var out = new AtomicReference<EventRegistration>();
        TenantContext.runAs(somerset(), () -> {
            var c = contacts.findFirstByEmailIgnoreCaseOrderByCreatedAtAsc(email).orElseThrow();
            out.set(registrations.search(EVENT, c.getId(), PageRequest.of(0, 10)).getContent().get(0));
        });
        return out.get();
    }

    private static String tag() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private TenantContext.TenantRef somerset() {
        return tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow().toRef();
    }
}
