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
        when(mailer.send(anyString(), anyString(), anyString(), any())).thenReturn(true);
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
        verify(mailer, times(1)).send(eq(email), eq("Happy birthday, Bhakta" + tag + "!"), contains("we wish you a very happy birthday"), eq(copyTo()));
        verify(mailer, times(1)).send(eq(email), eq("Happy birthday to Radha" + tag + "!"), contains("we wish Radha" + tag), eq(copyTo()));
        verify(mailer, never()).send(eq(email), contains("Gopal" + tag), anyString(), any());   // not the child's birthday
        verify(mailer, never()).send(eq(optedOut), anyString(), anyString(), any());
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
