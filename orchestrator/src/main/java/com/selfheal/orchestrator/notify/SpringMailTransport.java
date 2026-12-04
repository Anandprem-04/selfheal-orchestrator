package com.selfheal.orchestrator.notify;

import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.util.List;

/**
 * Sends email through Spring's mail support. The mail server is set with the
 * {@code SPRING_MAIL_*} settings in .env: Mailpit for local testing, or a real SMTP
 * server such as Gmail with an app password (see docs/01-getting-started-windows.md).
 */
public final class SpringMailTransport implements MailTransport {

    private final JavaMailSender sender;

    public SpringMailTransport(JavaMailSender sender) {
        this.sender = sender;
    }

    @Override
    public void send(String from, List<String> to, String subject, String body) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to.toArray(new String[0]));
        message.setSubject(subject);
        message.setText(body);
        sender.send(message);
    }
}
