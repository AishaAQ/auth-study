package com.backend.auth.email;

public interface EmailSender {
	void send(EmailMessage message);
}
