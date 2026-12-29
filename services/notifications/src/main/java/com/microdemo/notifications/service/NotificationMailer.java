package com.microdemo.notifications.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/**
 * Thin wrapper around Spring's JavaMailSender so notification delivery is a
 * simple call that throws on failure and can be unit tested independently.
 */
@Component
public class NotificationMailer {

    private final JavaMailSender sender;
    private final String from;

    public NotificationMailer(JavaMailSender sender,
                              @Value("${notifications.mail.from:library@micro-demo.local}") String from) {
        this.sender = sender;
        this.from = from;
    }

    public void send(String to, String subject, String body) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject(subject);
        message.setText(body);
        sender.send(message);
    }
}
