package com.backend.auth.web.user;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;

import com.backend.auth.BaseIntegrationTest;

import jakarta.servlet.http.Cookie;

/**
 * PUT /api/me/password.
 * Order within the file: happy path -> unauthenticated -> wrong current password
 * -> validation -> security.
 *
 * Statuses follow AccountService:
 *  - wrong current password  -> 403
 *  - new == current          -> 400
 *  - account has no password -> 400
 *
 * Cookie attributes for this endpoint are covered in SessionCookieTest.
 *
 * ASSUMPTION: a successful change deletes ALL of the user's old sessions and issues one new one
 * (done by the five-argument AccountService.changePassword the controller calls).
 *
 * Assumes BaseIntegrationTest provides: mockMvc, jdbcTemplate, sessionRepository,
 * registerAndGetCookie, loginAndGetCookie.
 */
@DisplayName("PUT /api/me/password (change password)")
class ChangePasswordTest extends BaseIntegrationTest {

    private static final String OLD_PASSWORD = "Password123!";
    private static final String NEW_PASSWORD = "NewPassword456!";

    // --- Happy path ---

    @Test
    @DisplayName("Old password stops working and the new one works")
    void changesPassword() throws Exception {
        Cookie cookie = registerAndGetCookie("alice@example.com", OLD_PASSWORD);

        changePassword(cookie, OLD_PASSWORD, NEW_PASSWORD)
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "alice@example.com", "password": "%s"}
                """.formatted(OLD_PASSWORD)))
                .andExpect(status().isUnauthorized());

        loginAndGetCookie("alice@example.com", NEW_PASSWORD);
    }

    @Test
    @DisplayName("Ends all of the user's old sessions, issues one new one, and leaves other users alone")
    void rotatesSessions() throws Exception {
        Cookie aliceDevice1 = registerAndGetCookie("alice@example.com", OLD_PASSWORD);
        Cookie aliceDevice2 = loginAndGetCookie("alice@example.com", OLD_PASSWORD);
        Cookie bob = registerAndGetCookie("bob@example.com", OLD_PASSWORD);
        long before = sessionRepository.count();

        MvcResult result = changePassword(aliceDevice1, OLD_PASSWORD, NEW_PASSWORD)
                .andExpect(status().isOk())
                .andExpect(cookie().exists("SessionToken"))
                .andReturn();
        Cookie fresh = result.getResponse().getCookie("SessionToken");

        assertNotNull(fresh);
        assertNotEquals(aliceDevice1.getValue(), fresh.getValue());
        assertNotEquals(aliceDevice2.getValue(), fresh.getValue());

        // two of Alice's sessions removed, one new one added
        assertEquals(before - 2 + 1, sessionRepository.count());
        assertTrue(sessionRepository.findBySessionToken(aliceDevice1.getValue()).isEmpty());
        assertTrue(sessionRepository.findBySessionToken(aliceDevice2.getValue()).isEmpty());
        assertTrue(sessionRepository.findBySessionToken(fresh.getValue()).isPresent());
        assertTrue(sessionRepository.findBySessionToken(bob.getValue()).isPresent());

        // what a thief holding an old cookie would see: nothing works any more
        mockMvc.perform(get("/api/me/profile").cookie(aliceDevice1)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/me/profile").cookie(aliceDevice2)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/me/profile").cookie(fresh)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("Returns 200 with an empty body and a replacement cookie")
    void successBody_isEmpty() throws Exception {
        Cookie cookie = registerAndGetCookie("alice@example.com", OLD_PASSWORD);

        String body = changePassword(cookie, OLD_PASSWORD, NEW_PASSWORD)
                .andExpect(status().isOk())
                .andExpect(cookie().exists("SessionToken"))
                .andReturn().getResponse().getContentAsString();

        assertTrue(body.isEmpty(), "Change password should not return a body, but got: " + body);
    }

    // --- Unauthenticated ---

    @Test
    @DisplayName("No cookie returns 401")
    void noCookie_unauthorized() throws Exception {
        mockMvc.perform(put("/api/me/password")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(OLD_PASSWORD, NEW_PASSWORD)))
                .andExpect(status().isUnauthorized())
                .andExpect(cookie().doesNotExist("SessionToken"));
    }

    @Test
    @DisplayName("No cookie with an invalid body still returns 401, not 400")
    void noCookie_invalidBody_unauthorized() throws Exception {
        mockMvc.perform(put("/api/me/password")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
                .andExpect(status().isUnauthorized());
    }

    // --- Wrong current password / business rules ---

    @Test
    @DisplayName("Wrong current password returns 403 and nothing changes")
    void wrongCurrentPassword_forbidden() throws Exception {
        Cookie cookie = registerAndGetCookie("alice@example.com", OLD_PASSWORD);

        assertRejected(cookie, body("WrongPassword!", NEW_PASSWORD), status().isForbidden());
    }

    @Test
    @DisplayName("New password equal to the current one returns 400 and nothing changes")
    void newSameAsCurrent_badRequest() throws Exception {
        Cookie cookie = registerAndGetCookie("alice@example.com", OLD_PASSWORD);

        assertRejected(cookie, body(OLD_PASSWORD, OLD_PASSWORD), status().isBadRequest());
    }

    @Test
    @DisplayName("Account with no password set returns 400 and issues no cookie")
    void noPasswordSet_badRequest() throws Exception {
        Cookie cookie = registerAndGetCookie("alice@example.com", OLD_PASSWORD);
        jdbcTemplate.update("DELETE FROM email_auth");   // simulates an account created another way
        long sessionsBefore = sessionRepository.count();

        changePassword(cookie, OLD_PASSWORD, NEW_PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(cookie().doesNotExist("SessionToken"));

        assertEquals(sessionsBefore, sessionRepository.count());
    }

    // --- Validation (400): every case must also change nothing ---

    @Test
    @DisplayName("Missing current password returns 400 and nothing changes")
    void missingCurrentPassword_badRequest() throws Exception {
        Cookie cookie = registerAndGetCookie("alice@example.com", OLD_PASSWORD);

        assertRejected(cookie, """
            {"newPassword": "%s"}
        """.formatted(NEW_PASSWORD), status().isBadRequest());
    }

    @Test
    @DisplayName("Missing new password returns 400 and nothing changes")
    void missingNewPassword_badRequest() throws Exception {
        Cookie cookie = registerAndGetCookie("alice@example.com", OLD_PASSWORD);

        assertRejected(cookie, """
            {"currentPassword": "%s"}
        """.formatted(OLD_PASSWORD), status().isBadRequest());
    }

    @Test
    @DisplayName("Blank new password returns 400 and nothing changes")
    void blankNewPassword_badRequest() throws Exception {
        Cookie cookie = registerAndGetCookie("alice@example.com", OLD_PASSWORD);

        assertRejected(cookie, body(OLD_PASSWORD, ""), status().isBadRequest());
    }

    @Test
    @DisplayName("New password shorter than 8 characters returns 400 and nothing changes")
    void tooShortNewPassword_badRequest() throws Exception {
        Cookie cookie = registerAndGetCookie("alice@example.com", OLD_PASSWORD);

        assertRejected(cookie, body(OLD_PASSWORD, "Abcd12!"), status().isBadRequest());   // 7 chars
    }

    @Test
    @DisplayName("Oversized new password is rejected with a 4xx, not a 500, and nothing changes")
    void oversizedNewPassword_clientError() throws Exception {
        Cookie cookie = registerAndGetCookie("alice@example.com", OLD_PASSWORD);

        assertRejected(cookie, body(OLD_PASSWORD, "a".repeat(100_000)), status().is4xxClientError());
    }

    @Test
    @DisplayName("Malformed JSON returns 400 and nothing changes")
    void malformedJson_badRequest() throws Exception {
        Cookie cookie = registerAndGetCookie("alice@example.com", OLD_PASSWORD);

        assertRejected(cookie, "{not json", status().isBadRequest());
    }

    // --- Security ---

    @Test
    @DisplayName("New password is stored hashed, and the stored hash actually changes")
    void newPasswordStoredHashed() throws Exception {
        Cookie cookie = registerAndGetCookie("alice@example.com", OLD_PASSWORD);
        List<Map<String, Object>> before = jdbcTemplate.queryForList("SELECT * FROM email_auth");

        changePassword(cookie, OLD_PASSWORD, NEW_PASSWORD).andExpect(status().isOk());

        // Reads the raw row so the test doesn't depend on entity getter names.
        List<Map<String, Object>> after = jdbcTemplate.queryForList("SELECT * FROM email_auth");

        assertEquals(1, after.size());
        assertNotEquals(before, after, "Stored credentials did not change");
        for (Object value : after.get(0).values()) {
            if (value != null) {
                assertFalse(value.toString().contains(NEW_PASSWORD),
                        "Plaintext password found in the stored row");
            }
        }
    }

    // =====================================================================
    // Helpers
    // =====================================================================

    private ResultActions changePassword(Cookie cookie, String current, String next) throws Exception {
        return mockMvc.perform(put("/api/me/password")
                .cookie(cookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(current, next)));
    }

    private static String body(String current, String next) {
        return """
            {"currentPassword": "%s", "newPassword": "%s"}
        """.formatted(current, next);
    }

    /**
     * Sends the request and asserts it was refused and changed nothing:
     * no new cookie, same sessions, same stored credentials, the caller's session still
     * works, and the old password still logs in.
     */
    private void assertRejected(Cookie cookie, String json, ResultMatcher expectedStatus) throws Exception {
        long sessionsBefore = sessionRepository.count();
        List<Map<String, Object>> credentialsBefore = jdbcTemplate.queryForList("SELECT * FROM email_auth");

        mockMvc.perform(put("/api/me/password")
                .cookie(cookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json))
                .andExpect(expectedStatus)
                .andExpect(cookie().doesNotExist("SessionToken"));

        assertEquals(sessionsBefore, sessionRepository.count(), "Sessions changed after a rejected request");
        assertEquals(credentialsBefore, jdbcTemplate.queryForList("SELECT * FROM email_auth"),
                "Stored credentials changed after a rejected request");

        mockMvc.perform(get("/api/me/profile").cookie(cookie)).andExpect(status().isOk());
        loginAndGetCookie("alice@example.com", OLD_PASSWORD);
    }
}