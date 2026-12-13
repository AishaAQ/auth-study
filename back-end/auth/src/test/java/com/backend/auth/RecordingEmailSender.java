package com.backend.auth;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.backend.auth.email.EmailMessage;
import com.backend.auth.email.EmailSender;

@Component
@Profile("test")
public class RecordingEmailSender implements EmailSender {

    private final List<EmailMessage> sent = new CopyOnWriteArrayList<>();
    private volatile boolean failNext = false;

    @Override
    public void send(EmailMessage message) {
        if (failNext) {
            failNext = false;
            throw new IllegalStateException("Simulated mail outage");
        }
        sent.add(message);
    }

    public List<EmailMessage> sent() { return List.copyOf(sent); }
    public void failNextSend() { failNext = true; }
    public void reset() { sent.clear(); failNext = false; }
}