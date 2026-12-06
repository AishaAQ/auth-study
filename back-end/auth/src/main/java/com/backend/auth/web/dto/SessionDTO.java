package com.backend.auth.web.dto;

import java.time.Instant;
import java.util.UUID;

import com.backend.auth.model.Session;

public record SessionDTO(
        UUID sessionId,
        Instant createdAt,
        Instant lastSeenAt,
        Instant expiresAt,
        String userAgent,
        String ipAddress) {

    public static SessionDTO from(Session s) {
        return new SessionDTO(
                s.getSessionId(),
                s.getCreatedAt(),
                s.getLastSeenAt(),
                s.getExpiresAt(),
                s.getUserAgent(),
                s.getIpAddress());
    }
}