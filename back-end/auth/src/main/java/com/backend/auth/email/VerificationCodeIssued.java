package com.backend.auth.email;

import java.time.Duration;

public record VerificationCodeIssued(String email, String code, Duration validity) {}