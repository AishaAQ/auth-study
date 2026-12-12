package com.backend.auth.web.security;

import jakarta.servlet.http.HttpServletRequest;

public record ClientInfo(String userAgent, String ipAddress) {

    private static final int MAX_LENGTH = 255;   // matches the default varchar(255) column
    private static final String UNKNOWN = "Unknown Device/Script";

    public static ClientInfo from(HttpServletRequest request) {
        String userAgent = request.getHeader("User-Agent");
        if (userAgent == null || userAgent.isBlank()) {
            userAgent = UNKNOWN;
        }
        return new ClientInfo(truncate(userAgent), truncate(request.getRemoteAddr()));
    }

    private static String truncate(String value) {
        return value.length() <= MAX_LENGTH ? value : value.substring(0, MAX_LENGTH);
    }
}