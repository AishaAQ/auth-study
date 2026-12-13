package com.backend.auth.email;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Dev only: prints the email to the console instead of sending it. Never runs in test or prod. */
@Component
@Profile("!test & !prod")
public class LoggingEmailSender implements EmailSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingEmailSender.class);

    @Override
    public void send(EmailMessage message) {
        log.info("\n--- EMAIL (not sent, dev mode) ---\nTo: {}\nSubject: {}\n\n{}\n----------------------------------",
                message.to(), message.subject(), message.body());
    }
}