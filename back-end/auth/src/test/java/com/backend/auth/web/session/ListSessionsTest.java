package com.backend.auth.web.session;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import com.backend.auth.BaseIntegrationTest;

import jakarta.servlet.http.Cookie;

/**
 * GET /api/auth/sessions: lists the CURRENT USER's active sessions.
 * Any authenticated user may call it (no ADMIN role).
 *
 * Assumes the response is a JSON array of SessionSummary objects with a "sessionId" field
 * and that BaseIntegrationTest provides sessionIdFor(Cookie).
 */
@DisplayName("GET /api/auth/sessions (list my sessions)")
class ListSessionsTest extends BaseIntegrationTest {

    // --- Happy path ---

    @Test
    @DisplayName("Regular user lists only their own active sessions")
    void listsOnlyCallersSessions() throws Exception {
        Cookie alice1 = registerAndGetCookie("alice@example.com", "Password123!");
        Cookie alice2 = loginAndGetCookie("alice@example.com", "Password123!");
        Cookie bob = registerAndGetCookie("bob@example.com", "Password123!");

        mockMvc.perform(get("/api/auth/sessions").cookie(alice1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[*].sessionId", containsInAnyOrder(
                        sessionIdFor(alice1).toString(),
                        sessionIdFor(alice2).toString())))
                .andExpect(jsonPath("$[*].sessionId",
                        not(hasItem(sessionIdFor(bob).toString()))));
    }

    @Test
    @DisplayName("A revoked session no longer appears in the list")
    void revokedSession_notListed() throws Exception {
        Cookie first = registerAndGetCookie("alice@example.com", "Password123!");
        Cookie second = loginAndGetCookie("alice@example.com", "Password123!");

        mockMvc.perform(delete("/api/auth/sessions/" + sessionIdFor(first)).cookie(second))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/auth/sessions").cookie(second))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    @DisplayName("Lists device details for each session and never exposes the user relation")
    void listsDeviceDetails() throws Exception {
        registerAndGetCookie("alice@example.com", "Password123!");

        MvcResult login = mockMvc.perform(post("/api/auth/sessions")
                .header("User-Agent", "TestBrowser/1.0")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "alice@example.com", "password": "Password123!"}
                """))
                .andExpect(status().isOk())
                .andReturn();
        Cookie cookie = login.getResponse().getCookie("SessionToken");

        mockMvc.perform(get("/api/auth/sessions").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.userAgent == 'TestBrowser/1.0')]").exists())
                .andExpect(jsonPath("$[0].sessionToken").doesNotExist())
                .andExpect(jsonPath("$[0].user").doesNotExist());
    }

    // --- Unauthenticated ---

    @Test
    @DisplayName("No cookie returns 401")
    void noCookie_unauthorized() throws Exception {
        mockMvc.perform(get("/api/auth/sessions"))
                .andExpect(status().isUnauthorized());
    }

    // --- Security ---

    @Test
    @DisplayName("Response never exposes raw session tokens, the caller's or anyone else's")
    void doesNotLeakTokens() throws Exception {
        Cookie alice1 = registerAndGetCookie("alice@example.com", "Password123!");
        Cookie alice2 = loginAndGetCookie("alice@example.com", "Password123!");
        Cookie bob = registerAndGetCookie("bob@example.com", "Password123!");

        String body = mockMvc.perform(get("/api/auth/sessions").cookie(alice1))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertFalse(body.contains(alice1.getValue()));
        assertFalse(body.contains(alice2.getValue()));
        assertFalse(body.contains(bob.getValue()));
    }
}