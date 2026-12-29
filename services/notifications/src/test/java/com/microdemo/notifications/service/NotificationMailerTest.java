package com.microdemo.notifications.service;

import org.junit.jupiter.api.Test;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationMailerTest {

    @Test
    void sendPropagatesSmtpFailuresSoTheServiceCanRecordThem() {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost("127.0.0.1");
        sender.setPort(1);
        Properties properties = new Properties();
        properties.put("mail.smtp.connectiontimeout", "200");
        properties.put("mail.smtp.timeout", "200");
        sender.setJavaMailProperties(properties);
        NotificationMailer mailer = new NotificationMailer(sender, "library@micro-demo.local");

        assertThatThrownBy(() -> mailer.send("member1@library.test", "Subject", "Body"))
                .isInstanceOf(MailException.class);
    }
}
