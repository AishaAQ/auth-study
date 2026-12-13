package com.backend.auth.email;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class VerificationEmailListener {

    private static final Logger log = LoggerFactory.getLogger(VerificationEmailListener.class);

    private final EmailSender emailSender;

    public VerificationEmailListener(EmailSender emailSender) {
        this.emailSender = emailSender;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCodeIssued(VerificationCodeIssued event) {
        String body = """
                Your verification code is: %s

                It expires in %d minutes.

                If you didn't request this, you can ignore this email.
                """.formatted(event.code(), event.validity().toMinutes());

        try {
            emailSender.send(new EmailMessage(event.email(), "Your verification code", body));
        } catch (RuntimeException e) {
            // The code is already saved; the user can request another after the cooldown.
            log.error("Failed to send verification email", e);
        }
    }
}