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
 * Sends plain-text emails (password links). Works only when SMTP is configured; otherwise {@link #enabled()} is
 * false and admins hand out temporary passwords instead. Any SMTP service works: Google Workspace, Brevo, Amazon SES.
 */
@Component
public class Mailer {

    private static final Logger log = LoggerFactory.getLogger(Mailer.class);

    private final ObjectProvider<JavaMailSender> sender;
    private final String from;
    private final boolean logLinks;

    Mailer(ObjectProvider<JavaMailSender> sender, @Value("${sevadesk.mail.from:}") String from,
           @Value("${sevadesk.mail.log-links:false}") boolean logLinks) {
        this.sender = sender;
        this.from = from;
        this.logLinks = logLinks;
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
        if (logLinks) log.info("[dev] Email to {}: {}\n{}", to, subject, text);
        if (!enabled()) return false;
        try {
            var message = new SimpleMailMessage();
            message.setFrom(from);
            message.setTo(to);
            if (bcc != null && !bcc.isBlank() && !bcc.strip().equalsIgnoreCase(to)) message.setBcc(bcc.strip());
            message.setSubject(subject);
            message.setText(text);
            sender.getObject().send(message);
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
     * Sends a plain-text email with one attachment (e.g. a PDF letter).
     * @throws MailSendFailed with the mail server's reason
     */
    public void sendWithAttachment(String to, String subject, String text, String fileName, byte[] file, String contentType) {
        if (logLinks) log.info("[dev] Email to {} with {}: {}\n{}", to, fileName, subject, text);
        if (!enabled()) throw new MailSendFailed("Email is not set up on the server");
        try {
            var message = sender.getObject().createMimeMessage();
            var helper = new org.springframework.mail.javamail.MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(from);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(text, false);
            helper.addAttachment(fileName, new org.springframework.core.io.ByteArrayResource(file), contentType);
            sender.getObject().send(message);
        } catch (MailException | jakarta.mail.MessagingException e) {
            throw new MailSendFailed(e.getMessage());
        }
    }

    /** An email the mail server did not accept. */
    public static class MailSendFailed extends RuntimeException {
        public MailSendFailed(String message) { super(message); }
    }
}
