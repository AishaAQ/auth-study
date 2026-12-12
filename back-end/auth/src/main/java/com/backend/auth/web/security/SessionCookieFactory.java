package com.backend.auth.web.security;

import java.time.Duration;

import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import com.backend.auth.config.AuthProperties;

@Component
public class SessionCookieFactory {

    private static final String NAME = "SessionToken";
    private final AuthProperties authProperties;

    public SessionCookieFactory(AuthProperties authProperties) {
        this.authProperties = authProperties;
    }

    public ResponseCookie create(String token) {
        return base(token).maxAge(authProperties.session().lifetime()).build();
    }

    public ResponseCookie clear() {
        return base("").maxAge(Duration.ZERO).build();
    }

    private ResponseCookie.ResponseCookieBuilder base(String value) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(true)
                .path("/")
                .sameSite("Lax");
    }
}