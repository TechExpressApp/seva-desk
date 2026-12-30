package com.sevadesk;

import com.sevadesk.contacts.Contact;
import com.sevadesk.contacts.ContactRepository;
import com.sevadesk.contacts.Family;
import com.sevadesk.greetings.BirthdayGreetings;
import com.sevadesk.greetings.BirthdayGreetingsAccess;
import com.sevadesk.platform.Mailer;
import com.sevadesk.platform.TenantContext;
import com.sevadesk.platform.TenantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Birthday wishes for devotees, spouses and children: once a day, only to contacts who are OK to email. */
class BirthdayGreetingTests extends PostgresTestBase {

    @Autowired BirthdayGreetings greetings;
    @Autowired ContactRepository contacts;
    @Autowired TenantRepository tenants;
    @MockitoBean Mailer mailer;

    @BeforeEach
    void setUp() {
        clearInvocations(mailer);
        when(mailer.enabled()).thenReturn(true);
        when(mailer.sendHtmlWithCopy(anyString(), anyString(), anyString(), anyString(), any())).thenReturn(true);
    }

    @Test
    void theEmailUsesTheTemplesWordsWithADonateButton() throws Exception {
        var settings = new BirthdayGreetings.Settings("Sri Sri Radha Madhava", "Your well wishers\n\nISKCON Somerset Team",
                "Donate to New Temple project", "https://live.iskconsomerset.org/donate");
        var g = new BirthdayGreetings.Greeting(UUID.randomUUID(), "x@example.com", "Gopi", "Gopi Krishna <Penugonda>", "Gopi", false);
        var letter = BirthdayGreetings.letter(g, "ISKCON Somerset", settings);
        assertThat(letter.subject()).isEqualTo("Birthday blessings from Sri Sri Radha Madhava \u2013 ISKCON Somerset.");
        assertThat(letter.text()).startsWith("Respected Gopi Krishna <Penugonda>,\n\nPlease accept our humble obeisances")
                .contains("(SB 5.18.9)").contains("...and be happy.").contains("ISKCON Somerset Team")
                .contains("Donate to New Temple project: https://live.iskconsomerset.org/donate\n")
                .endsWith("\nIf you would rather not receive these emails, just reply and let us know.\n");
        assertThat(letter.html()).contains("Respected Gopi Krishna &lt;Penugonda&gt;,")       // names are escaped
                .contains("<a href=\"https://live.iskconsomerset.org/donate\"").contains(">Donate to New Temple project</a>");
        var family = BirthdayGreetings.letter(new BirthdayGreetings.Greeting(UUID.randomUUID(), "x@example.com", "Gopi",
                "Gopi Krishna", "Radhika", true), "ISKCON Somerset", settings);
        assertThat(family.text()).contains("Wishing Radhika a very Happy Birthday!").contains("upon Radhika today")
                .contains("Radhika\u2019s spiritual welfare");
        // a temple without settings still gets a sensible email, without a button
        var plain = BirthdayGreetings.letter(g, "Temple", BirthdayGreetings.Settings.from(null, "Temple"));
        assertThat(plain.html()).doesNotContain("<a href").contains("just reply and let us know.");

        String out = System.getenv("BIRTHDAY_SAMPLE_DIR");                // write a sample, when checking by hand
        if (out != null) {
            var sample = BirthdayGreetings.letter(new BirthdayGreetings.Greeting(UUID.randomUUID(), "x@example.com",
                    System.getenv("BIRTHDAY_SAMPLE_FIRST"), System.getenv("BIRTHDAY_SAMPLE_NAME"), System.getenv("BIRTHDAY_SAMPLE_FIRST"), false),
                    "ISKCON Somerset", new BirthdayGreetings.Settings("Sri Sri Radha Madhava",
                            "Your well wishers\n\nISKCON Somerset Team\n\n490 Demott Ln\nSomerset\nNJ 08873\nUSA\nPhone: 201-208-8976\nEmail: info@iskconsomerset.org",
                            "Donate to New Temple project", "https://live.iskconsomerset.org/donate"));
            java.nio.file.Files.writeString(java.nio.file.Path.of(out, "subject.txt"), sample.subject());
            java.nio.file.Files.writeString(java.nio.file.Path.of(out, "body.txt"), sample.text());
            java.nio.file.Files.writeString(java.nio.file.Path.of(out, "body.html"), sample.html());
        }
    }

    @Test
    void devoteesSpousesAndChildrenAreGreetedOnceOnTheirBirthday() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        LocalDate today = LocalDate.of(2031, 3, 14);
        String email = "bday-" + tag + "@example.com";
        String optedOut = "noemail-" + tag + "@example.com";
        TenantContext.runAs(somerset(), () -> {
            var c = new Contact("Bhakta" + tag, "Das");
            c.setEmail(email);
            c.setConsentEmail(true);
            c.setBirthDate(LocalDate.of(1990, 3, 14));
            c.setFamily(new Family(new Family.Member("Radha" + tag, LocalDate.of(1992, 3, 14)),
                    List.of(new Family.Member("Gopal" + tag, LocalDate.of(2015, 7, 1)))));
            contacts.save(c);
            var dup = new Contact("Bhakta" + tag, "Das");                  // the same person entered twice
            dup.setEmail(email.toUpperCase());
            dup.setConsentEmail(true);
            dup.setBirthDate(LocalDate.of(1990, 3, 14));
            contacts.save(dup);
            var no = new Contact("Quiet" + tag, null);
            no.setEmail(optedOut);
            no.setConsentEmail(false);
            no.setBirthDate(LocalDate.of(1980, 3, 14));
            contacts.save(no);
            contacts.flush();

            greetings.sendFor(today);
            greetings.sendFor(today);                                       // again (e.g. after a restart): nothing new
        });
        String subject = "Birthday blessings from Sri Sri Radha Madhava \u2013 ISKCON Somerset.";
        verify(mailer, times(1)).sendHtmlWithCopy(eq(email), eq(subject), contains("Wishing you a very Happy Birthday!"),
                contains("Donate to New Temple project"), eq(copyTo()));
        verify(mailer, times(1)).sendHtmlWithCopy(eq(email), eq(subject), contains("Wishing Radha" + tag + " a very Happy Birthday!"),
                contains("Radha" + tag), eq(copyTo()));
        verify(mailer, times(2)).sendHtmlWithCopy(eq(email), anyString(), contains("Respected Bhakta" + tag + " Das,"), anyString(), any());
        verify(mailer, never()).sendHtmlWithCopy(eq(email), anyString(), contains("Gopal" + tag), anyString(), any());   // not the child's birthday
        verify(mailer, never()).sendHtmlWithCopy(eq(optedOut), anyString(), anyString(), anyString(), any());
    }

    @Test
    void leapDayBirthdaysAreGreetedOnThe28thInOtherYears() {
        LocalDate born = LocalDate.of(2000, 2, 29);
        assertThat(BirthdayGreetingsAccess.isBirthday(born, LocalDate.of(2031, 2, 28))).isTrue();
        assertThat(BirthdayGreetingsAccess.isBirthday(born, LocalDate.of(2032, 2, 28))).isFalse();
        assertThat(BirthdayGreetingsAccess.isBirthday(born, LocalDate.of(2032, 2, 29))).isTrue();
    }

    private TenantContext.TenantRef somerset() {
        return tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow().toRef();
    }

    /** The temple's notification email, which gets a hidden copy of every greeting. */
    private String copyTo() {
        return tenants.findBySlugAndActiveTrue("iskconsomerset").orElseThrow().getNotificationEmail();
    }
}
