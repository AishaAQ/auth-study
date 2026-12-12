package com.backend.auth.web.session;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import com.backend.auth.BaseIntegrationTest;

import jakarta.servlet.http.Cookie;

/**
 * Everything about the SessionToken cookie itself, independent of what an endpoint does:
 *  - incoming: how the auth filter treats bad or misplaced tokens
 *  - outgoing: the attributes on every cookie we set, and on every cookie we clear
 *
 * Endpoint-specific cookie behaviour (e.g. "revoking ANOTHER session leaves my cookie alone")
 * stays in that endpoint's own test file.
 *
 * Assumes BaseIntegrationTest provides: mockMvc, registerAndGetCookie, loginAndGetCookie, sessionIdFor.
 */
@DisplayName("Session cookie")
class SessionCookieTest extends BaseIntegrationTest {

    private static final String PROBE = "/api/me/profile";

    // =====================================================================
    // Incoming: what the filter does with bad input
    // =====================================================================
    @Nested
    @DisplayName("Incoming cookie validation")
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
    }

    // =====================================================================
    // Outgoing: cookies we SET. Every flow that creates a session must go through
    // the same factory, so each one gets the same attributes.
    // =====================================================================
    @Nested
    @DisplayName("Cookie set on session creation")
    class SetCookieAttributes {

        @Test
        @DisplayName("Register sets a hardened cookie")
        void register_hardenedCookie() throws Exception {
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
        void login_hardenedCookie() throws Exception {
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
        @DisplayName("Change password sets a hardened replacement cookie")
        void changePassword_hardenedCookie() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            // ASSUMPTION: JSON keys match your ChangePasswordDTO fields.
            MvcResult result = mockMvc.perform(put("/api/me/password")
                    .cookie(cookie)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"currentPassword": "Password123!", "newPassword": "NewPassword456!"}
                    """))
                    .andExpect(status().isOk())
                    .andReturn();

            assertHardenedCookie(result);
        }
    }

    // =====================================================================
    // Outgoing: cookies we CLEAR. A browser only deletes a cookie when Path (and Domain)
    // match the original, so every clearing cookie must carry the same attributes.
    // =====================================================================
    @Nested
    @DisplayName("Cookie cleared on session end")
    class ClearCookieAttributes {

        @Test
        @DisplayName("Logout clears the cookie with matching attributes")
        void logout_clearsCookie() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            MvcResult result = mockMvc.perform(delete("/api/auth/sessions/current").cookie(cookie))
                    .andExpect(status().isNoContent())
                    .andReturn();

            assertClearingCookie(result);
        }

        @Test
        @DisplayName("Revoke all clears the cookie with matching attributes")
        void revokeAll_clearsCookie() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            MvcResult result = mockMvc.perform(delete("/api/auth/sessions").cookie(cookie))
                    .andExpect(status().isNoContent())
                    .andReturn();

            assertClearingCookie(result);
        }

        @Test
        @DisplayName("Revoking the current session by ID clears the cookie with matching attributes")
        void revokeCurrentById_clearsCookie() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            MvcResult result = mockMvc.perform(
                    delete("/api/auth/sessions/" + sessionIdFor(cookie)).cookie(cookie))
                    .andExpect(status().isNoContent())
                    .andReturn();

            assertClearingCookie(result);
        }
    }

    // =====================================================================
    // Helpers
    // =====================================================================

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

    private void assertClearingCookie(MvcResult result) {
        String setCookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);

        assertNotNull(setCookie, "Expected a Set-Cookie header that clears the cookie");
        assertThat(setCookie, allOf(
                containsString("SessionToken="),
                containsString("Max-Age=0"),
                containsString("HttpOnly"),
                containsString("Secure"),
                containsString("Path=/"),
                containsString("SameSite=")));
    }
}