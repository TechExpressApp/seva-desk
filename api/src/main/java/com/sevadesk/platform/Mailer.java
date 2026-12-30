package com.sevadesk.platform;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

/**
 * Sends plain-text emails (password links). Donation receipts and year-end letters go out from the donations address
 * ({@link From#DONATIONS}, sevadesk.mail.donations-from), everything else from sevadesk.mail.from. The donations address
 * can sign in to the same SMTP server with its own username and password (a separate mailbox); without them it uses the
 * main login (an alias of the main mailbox), and without a donations address at all it falls back to the main one. Works only when SMTP is configured; otherwise {@link #enabled()} is
 * false and admins hand out temporary passwords instead. Any SMTP service works: Google Workspace, Brevo, Amazon SES.
 */
@Component
public class Mailer {

    private static final Logger log = LoggerFactory.getLogger(Mailer.class);

    /** Which address an email goes out from. */
    public enum From { GENERAL, DONATIONS }

    private final ObjectProvider<JavaMailSender> sender;
    private final String from;
    private final String donationsFrom;
    private final String donationsUsername;
    private final String donationsPassword;
    private final boolean logLinks;
    private volatile JavaMailSender donationsSender;

    Mailer(ObjectProvider<JavaMailSender> sender, @Value("${sevadesk.mail.from:}") String from,
           @Value("${sevadesk.mail.log-links:false}") boolean logLinks,
           @Value("${sevadesk.mail.donations-from:}") String donationsFrom,
           @Value("${sevadesk.mail.donations-username:}") String donationsUsername,
           @Value("${sevadesk.mail.donations-password:}") String donationsPassword) {
        this.sender = sender;
        this.from = from;
        this.logLinks = logLinks;
        this.donationsFrom = donationsFrom;
        this.donationsUsername = donationsUsername;
        this.donationsPassword = donationsPassword;
    }

    /** The From address for this kind of email. */
    String fromFor(From kind) {
        return kind == From.DONATIONS && donationsFrom != null && !donationsFrom.isBlank() ? donationsFrom : from;
    }

    /** The mail sender for this kind of email: the donations mailbox's own login when it has one. */
    JavaMailSender senderFor(From kind) {
        JavaMailSender main = sender.getObject();
        if (kind != From.DONATIONS || donationsUsername == null || donationsUsername.isBlank()
                || donationsFrom == null || donationsFrom.isBlank() || !(main instanceof JavaMailSenderImpl impl)) return main;
        if (donationsSender == null) {
            synchronized (this) {
                if (donationsSender == null) {
                    var d = new JavaMailSenderImpl();
                    d.setHost(impl.getHost());
                    d.setPort(impl.getPort());
                    d.setProtocol(impl.getProtocol());
                    d.setDefaultEncoding(impl.getDefaultEncoding());
                    d.setJavaMailProperties(impl.getJavaMailProperties());
                    d.setUsername(donationsUsername.strip());
                    d.setPassword(donationsPassword);
                    donationsSender = d;
                }
            }
        }
        return donationsSender;
    }

    public boolean enabled() {
        var mail = sender.getIfAvailable();
        if (mail == null || from == null || from.isBlank()) return false;
        // Docker Compose passes SPRING_MAIL_HOST even when it is empty, which still creates a mail sender
        // (pointing at localhost). Treat a blank host as "email not set up".
        return !(mail instanceof JavaMailSenderImpl impl) || (impl.getHost() != null && !impl.getHost().isBlank());
    }

    /** @return true if the email was handed to the mail server */
    public boolean send(String to, String subject, String text) {
        return send(to, subject, text, null);
    }

    /**
     * @param bcc a hidden copy to this address (e.g. the temple's own inbox); null or blank for none
     * @return true if the email was handed to the mail server
     */
    public boolean send(String to, String subject, String text, String bcc) {
        return send(From.GENERAL, to, subject, text, bcc);
    }

    /**
     * @param kind which address it goes out from (donation receipts: {@link From#DONATIONS})
     * @return true if the email was handed to the mail server
     */
    public boolean send(From kind, String to, String subject, String text, String bcc) {
        if (logLinks) log.info("[dev] Email to {}: {}\n{}", to, subject, text);
        if (!enabled()) return false;
        try {
            var message = new SimpleMailMessage();
            message.setFrom(fromFor(kind));
            message.setTo(to);
            if (bcc != null && !bcc.isBlank() && !bcc.strip().equalsIgnoreCase(to)) message.setBcc(bcc.strip());
            message.setSubject(subject);
            message.setText(text);
            senderFor(kind).send(message);
            return true;
        } catch (MailException e) {
            log.error("Could not send email to {}: {}", to, e.getMessage());
            return false;
        }
    }

    /**
     * Sends an HTML email with a plain-text alternative (for mail apps that don't show HTML).
     * @param headers extra headers, e.g. List-Unsubscribe
     * @throws MailSendFailed with the mail server's reason, so bulk senders can record it per recipient
     */
    public void sendHtml(String to, String subject, String text, String html, java.util.Map<String, String> headers) {
        if (logLinks) log.info("[dev] HTML email to {}: {}\n{}", to, subject, text);
        if (!enabled()) throw new MailSendFailed("Email is not set up on the server");
        try {
            var message = sender.getObject().createMimeMessage();
            var helper = new org.springframework.mail.javamail.MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(from);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(text, html);
            for (var h : headers.entrySet()) message.setHeader(h.getKey(), h.getValue());
            sender.getObject().send(message);
        } catch (MailException | jakarta.mail.MessagingException e) {
            throw new MailSendFailed(e.getMessage());
        }
    }

    /**
     * Sends an HTML email with a plain-text alternative and an optional hidden copy, from the general address.
     * @param bcc a hidden copy to this address; null or blank for none
     * @return true if the email was handed to the mail server
     */
    public boolean sendHtmlWithCopy(String to, String subject, String text, String html, String bcc) {
        if (logLinks) log.info("[dev] HTML email to {}: {}\n{}", to, subject, text);
        if (!enabled()) return false;
        try {
            var message = sender.getObject().createMimeMessage();
            var helper = new org.springframework.mail.javamail.MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(from);
            helper.setTo(to);
            if (bcc != null && !bcc.isBlank() && !bcc.strip().equalsIgnoreCase(to)) helper.setBcc(bcc.strip());
            helper.setSubject(subject);
            helper.setText(text, html);
            sender.getObject().send(message);
            return true;
        } catch (MailException | jakarta.mail.MessagingException e) {
            log.error("Could not send email to {}: {}", to, e.getMessage());
            return false;
        }
    }

    /**
     * Sends a plain-text email with one attachment (e.g. a PDF letter).
     * @throws MailSendFailed with the mail server's reason
     */
    public void sendWithAttachment(String to, String subject, String text, String fileName, byte[] file, String contentType) {
        sendWithAttachment(From.GENERAL, to, subject, text, fileName, file, contentType);
    }

    /**
     * @param kind which address it goes out from (donation letters: {@link From#DONATIONS})
     * @throws MailSendFailed with the mail server's reason
     */
    public void sendWithAttachment(From kind, String to, String subject, String text, String fileName, byte[] file,
                                   String contentType) {
        if (logLinks) log.info("[dev] Email to {} with {}: {}\n{}", to, fileName, subject, text);
        if (!enabled()) throw new MailSendFailed("Email is not set up on the server");
        try {
            var message = senderFor(kind).createMimeMessage();
            var helper = new org.springframework.mail.javamail.MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(fromFor(kind));
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(text, false);
            helper.addAttachment(fileName, new org.springframework.core.io.ByteArrayResource(file), contentType);
            senderFor(kind).send(message);
        } catch (MailException | jakarta.mail.MessagingException e) {
            throw new MailSendFailed(e.getMessage());
        }
    }

    /** An email the mail server did not accept. */
    public static class MailSendFailed extends RuntimeException {
        public MailSendFailed(String message) { super(message); }
    }
}
