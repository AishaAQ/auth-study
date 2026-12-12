package com.backend.auth.web.session;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import com.backend.auth.BaseIntegrationTest;
import com.backend.auth.model.User;
import com.backend.auth.model.UserRole;
import com.jayway.jsonpath.JsonPath;

import jakarta.servlet.http.Cookie;

/**
 * Rules about the session mechanism itself (auth filter + session creation),
 * independent of any one controller. /api/me/profile is used as a neutral
 * "am I authenticated?" probe and /users as the "am I an admin?" probe.
 *
 * Assumes BaseIntegrationTest provides: mockMvc, sessionRepository, userRepository,
 * registerAndGetCookie, loginAndGetCookie, sessionIdFor, adminCookie.
 */
@DisplayName("Session lifecycle")
class SessionLifecycleTest extends BaseIntegrationTest {

    private static final String PROBE = "/api/me/profile";
    private static final String ADMIN_PROBE = "/api/users";

    // =====================================================================
    // Cookie validation: what the filter does with bad input
    // =====================================================================
    @Nested
    @DisplayName("Cookie validation")
    class CookieValidation {

        @Test
        @DisplayName("Garbage cookie value is rejected with 401")
        void garbageCookie_unauthorized() throws Exception {
            mockMvc.perform(get(PROBE).cookie(new Cookie("SessionToken", "not-a-real-token")))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Empty cookie value is rejected with 401")
        void emptyCookie_unauthorized() throws Exception {
            mockMvc.perform(get(PROBE).cookie(new Cookie("SessionToken", "")))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Blank cookie value is rejected with 401")
        void blankCookie_unauthorized() throws Exception {
            mockMvc.perform(get(PROBE).cookie(new Cookie("SessionToken", "   ")))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Oversized cookie value is rejected with 401, not a 500")
        void oversizedCookie_unauthorized() throws Exception {
            mockMvc.perform(get(PROBE).cookie(new Cookie("SessionToken", "a".repeat(10_000))))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("A valid token sent as a Bearer header does not authenticate")
        void tokenInAuthorizationHeader_unauthorized() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            mockMvc.perform(get(PROBE).header(HttpHeaders.AUTHORIZATION, "Bearer " + cookie.getValue()))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("A valid token sent as a query parameter does not authenticate")
        void tokenInQueryParam_unauthorized() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            mockMvc.perform(get(PROBE).param("SessionToken", cookie.getValue()))
                    .andExpect(status().isUnauthorized());
        }

        @Disabled("TODO: revisit when account deletion exists (FK from email_auth/sessions)")
        @Test
        @DisplayName("Session whose user was deleted is rejected with 401")
        void deletedUser_unauthorized() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");
            UUID userId = userIdFor(cookie);

            // Needs a decision on cascades (email_auth, sessions) before this can work.
            userRepository.deleteById(userId);

            mockMvc.perform(get(PROBE).cookie(cookie))
                    .andExpect(status().isUnauthorized());
        }
    }

    // =====================================================================
    // Expiry
    // =====================================================================
    @Nested
    @DisplayName("Session expiry")
    class Expiry {

        @Test
        @DisplayName("Expired session is rejected with 401")
        void expiredSession_unauthorized() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            expire(cookie);

            mockMvc.perform(get(PROBE).cookie(cookie))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Expired session is also rejected on a state-changing endpoint")
        void expiredSession_rejectedOnDelete() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            expire(cookie);

            mockMvc.perform(delete("/api/auth/sessions/current").cookie(cookie))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Expiring one session does not affect the user's other sessions")
        void expiryIsPerSession() throws Exception {
            Cookie device1 = registerAndGetCookie("alice@example.com", "Password123!");
            Cookie device2 = loginAndGetCookie("alice@example.com", "Password123!");

            expire(device1);

            mockMvc.perform(get(PROBE).cookie(device1)).andExpect(status().isUnauthorized());
            mockMvc.perform(get(PROBE).cookie(device2)).andExpect(status().isOk());
        }

        // TODO (only if the filter updates lastSeenAt or slides expiry on use):
        //  - a request updates lastSeenAt
        //  - an already-expired session is NOT revived by being used
    }

    // =====================================================================
    // Token quality
    // =====================================================================
    @Nested
    @DisplayName("Token quality")
    class TokenQuality {

        @Test
        @DisplayName("Each login issues a distinct session token")
        void issuesUniqueTokens() throws Exception {
            Cookie first = registerAndGetCookie("alice@example.com", "Password123!");
            Cookie second = loginAndGetCookie("alice@example.com", "Password123!");

            assertNotEquals(first.getValue(), second.getValue());
        }

        @Test
        @DisplayName("Token is long enough to be unguessable")
        void tokenHasEnoughLength() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            // 128 bits of entropy is ~22 base64url chars or 32 hex chars. 32 is a safe floor.
            assertTrue(cookie.getValue().length() >= 32,
                    "Session token looks too short: " + cookie.getValue().length() + " chars");
        }

        @Test
        @DisplayName("Public sessionId is a different value from the secret token")
        void sessionIdIsNotTheToken() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            assertNotEquals(cookie.getValue(), sessionIdFor(cookie).toString());
        }

        @Test
        @DisplayName("Logging in while holding an old cookie issues a new token (no fixation)")
        void loginWithExistingCookie_issuesNewToken() throws Exception {
            Cookie old = registerAndGetCookie("alice@example.com", "Password123!");

            MvcResult result = mockMvc.perform(post("/api/auth/sessions")
                    .cookie(old)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"email": "alice@example.com", "password": "Password123!"}
                    """))
                    .andExpect(status().isOk())
                    .andReturn();

            Cookie fresh = result.getResponse().getCookie("SessionToken");
            assertNotNull(fresh);
            assertNotEquals(old.getValue(), fresh.getValue());
        }
    }

    // =====================================================================
    // Cookie attributes: same expectations for every flow that creates a session
    // =====================================================================
    @Nested
    @DisplayName("Session cookie attributes")
    class CookieAttributes {

        @Test
        @DisplayName("Register sets a hardened cookie")
        void register_cookieAttributes() throws Exception {
            MvcResult result = mockMvc.perform(post("/api/users")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"email": "alice@example.com", "password": "Password123!"}
                    """))
                    .andExpect(status().isCreated())
                    .andReturn();

            assertHardenedCookie(result);
        }

        @Test
        @DisplayName("Login sets a hardened cookie")
        void login_cookieAttributes() throws Exception {
            registerAndGetCookie("alice@example.com", "Password123!");

            MvcResult result = mockMvc.perform(post("/api/auth/sessions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"email": "alice@example.com", "password": "Password123!"}
                    """))
                    .andExpect(status().isOk())
                    .andReturn();

            assertHardenedCookie(result);
        }

        @Test
        @DisplayName("Logout clears the cookie with the same path it was set with")
        void logout_clearsWithMatchingPath() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            // Browsers only delete a cookie if Path (and Domain) match the original.
            mockMvc.perform(delete("/api/auth/sessions/current").cookie(cookie))
                    .andExpect(status().isNoContent())
                    .andExpect(cookie().maxAge("SessionToken", 0))
                    .andExpect(cookie().path("SessionToken", "/"));
        }

        private void assertHardenedCookie(MvcResult result) {
            String setCookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);

            assertNotNull(setCookie, "Expected a Set-Cookie header");
            assertThat(setCookie, allOf(
                    containsString("SessionToken="),
                    containsString("HttpOnly"),
                    containsString("Secure"), 
                    containsString("Path=/"),
                    containsString("SameSite="),
                    containsString("Max-Age=")));
        }
    }
    
    // =====================================================================
    // Client details recorded on session creation
    // =====================================================================
    @Nested
    @DisplayName("Client details recorded on session creation")
    class ClientDetails {

        @Test
        @DisplayName("Spoofed X-Forwarded-For is ignored")
        void spoofedForwardedFor_ignored() throws Exception {
            MvcResult result = mockMvc.perform(post("/api/users")
                    .header("X-Forwarded-For", "1.2.3.4")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"email": "alice@example.com", "password": "Password123!"}
                    """))
                    .andExpect(status().isCreated())
                    .andReturn();

            Cookie cookie = result.getResponse().getCookie("SessionToken");
            var session = sessionRepository.findBySessionToken(cookie.getValue()).orElseThrow();

            assertNotEquals("1.2.3.4", session.getIpAddress());
        }

        @Test
        @DisplayName("Oversized User-Agent is truncated instead of causing a 500")
        void oversizedUserAgent_truncated() throws Exception {
            MvcResult result = mockMvc.perform(post("/api/users")
                    .header("User-Agent", "a".repeat(10_000))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"email": "alice@example.com", "password": "Password123!"}
                    """))
                    .andExpect(status().isCreated())
                    .andReturn();

            Cookie cookie = result.getResponse().getCookie("SessionToken");
            var session = sessionRepository.findBySessionToken(cookie.getValue()).orElseThrow();

            assertTrue(session.getUserAgent().length() <= 255);
        }

        @Test
        @DisplayName("Missing User-Agent is stored as a placeholder")
        void missingUserAgent_placeholder() throws Exception {
            // MockMvc sends no User-Agent header unless one is set
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            var session = sessionRepository.findBySessionToken(cookie.getValue()).orElseThrow();

            assertEquals("Unknown Device/Script", session.getUserAgent());
        }
    }
    
    // =====================================================================
    // Role changes on live sessions
    // =====================================================================
    @Nested
    @DisplayName("Role changes on live sessions")
    class RoleChanges {

        @Test
        @DisplayName("Demoted admin loses admin access on an already-open session")
        void demotedAdmin_losesAccessImmediately() throws Exception {
            Cookie admin = adminCookie();

            mockMvc.perform(get(ADMIN_PROBE).cookie(admin))
                    .andExpect(status().isOk());

            UUID userId = userIdFor(admin);
            User user = userRepository.findById(userId).orElseThrow();
            user.setRole(UserRole.USER);
            userRepository.save(user);

            mockMvc.perform(get(ADMIN_PROBE).cookie(admin))
                    .andExpect(status().isForbidden());
        }
    }

    // =====================================================================
    // Helpers (specific to this file)
    // =====================================================================

    private void expire(Cookie sessionCookie) {
        var session = sessionRepository.findBySessionToken(sessionCookie.getValue())
                .orElseThrow(() -> new AssertionError("No session found for cookie value"));
        session.setExpiresAt(Instant.now().minusSeconds(60));
        sessionRepository.save(session);
    }

    private UUID userIdFor(Cookie sessionCookie) throws Exception {
        String body = mockMvc.perform(get(PROBE).cookie(sessionCookie))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.userId"));
    }
}