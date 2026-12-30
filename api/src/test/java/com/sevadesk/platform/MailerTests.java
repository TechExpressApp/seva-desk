package com.sevadesk.platform;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import static org.assertj.core.api.Assertions.assertThat;

/** Email counts as set up only with a mail server host and a From address. */
class MailerTests {

    @Test
    void aBlankHostMeansEmailIsOff() {
        assertThat(mailer(sender(""), "SevaDesk <no-reply@example.org>").enabled()).isFalse();
        assertThat(mailer(sender(null), "SevaDesk <no-reply@example.org>").enabled()).isFalse();
        assertThat(mailer(null, "SevaDesk <no-reply@example.org>").enabled()).isFalse();
        assertThat(mailer(sender("smtp.example.org"), "").enabled()).isFalse();
        assertThat(mailer(sender("smtp.example.org"), "SevaDesk <no-reply@example.org>").enabled()).isTrue();
    }

    @Test
    void donationEmailsGoOutFromTheDonationsAddressWithItsOwnLogin() {
        var main = sender("smtp.example.org");
        main.setUsername("info@example.org");
        main.setPort(587);
        var m = mailer(main, "Temple <info@example.org>", "Temple <donate@example.org>", "donate@example.org");
        assertThat(m.fromFor(Mailer.From.GENERAL)).isEqualTo("Temple <info@example.org>");
        assertThat(m.fromFor(Mailer.From.DONATIONS)).isEqualTo("Temple <donate@example.org>");
        assertThat(m.senderFor(Mailer.From.GENERAL)).isSameAs(main);
        var donations = (JavaMailSenderImpl) m.senderFor(Mailer.From.DONATIONS);
        assertThat(donations.getUsername()).isEqualTo("donate@example.org");
        assertThat(donations.getHost()).isEqualTo("smtp.example.org");
        assertThat(donations.getPort()).isEqualTo(587);

        // an alias of the main mailbox: same login; no donations address: the main one
        var alias = mailer(main, "Temple <info@example.org>", "Temple <donate@example.org>", "");
        assertThat(alias.senderFor(Mailer.From.DONATIONS)).isSameAs(main);
        var none = mailer(main, "Temple <info@example.org>", "", "donate@example.org");
        assertThat(none.fromFor(Mailer.From.DONATIONS)).isEqualTo("Temple <info@example.org>");
        assertThat(none.senderFor(Mailer.From.DONATIONS)).isSameAs(main);
    }

    private static JavaMailSenderImpl sender(String host) {
        var s = new JavaMailSenderImpl();
        s.setHost(host);
        return s;
    }

    private static Mailer mailer(JavaMailSender sender, String from) {
        return mailer(sender, from, "", "");
    }

    private static Mailer mailer(JavaMailSender sender, String from, String donationsFrom, String donationsUser) {
        var factory = new DefaultListableBeanFactory();
        if (sender != null) factory.registerSingleton("mail", sender);
        return new Mailer(factory.getBeanProvider(JavaMailSender.class), from, false, donationsFrom, donationsUser, "pw");
    }
}
