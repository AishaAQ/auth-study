package com.backend.auth.email;

public record EmailMessage(String to, String subject, String body) {}