package com.backend.auth.web.user;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;

import com.backend.auth.BaseIntegrationTest;
import com.jayway.jsonpath.JsonPath;

import jakarta.servlet.http.Cookie;

/**
 * POST /api/users (register).
 * Order within the file: happy path -> validation -> duplicates -> security.
 *
 * Defaults assumed (change the tests if your code differs):
 *  - duplicate email returns 409 Conflict
 *  - password policy is a minimum of 8 characters, nothing else
 *  - unknown JSON fields are ignored (the user is created as a normal USER)
 *  - emails are normalized to lowercase
 *
 * Cookie attributes and User-Agent / IP handling for this endpoint are covered in
 * SessionCookieTest and SessionLifecycleTest.
 *
 * Assumes BaseIntegrationTest provides: mockMvc, jdbcTemplate, userRepository,
 * sessionRepository, loginAndGetCookie.
 */
@DisplayName("POST /api/users (register)")
class RegisterTest extends BaseIntegrationTest {

    private static final String PASSWORD = "Password123!";

    // --- Happy path ---

    @Test
    @DisplayName("Returns 201 with a session cookie and a body containing only the email")
    void registers_returns201WithEmailOnly() throws Exception {
        String body = register(credentials("alice@example.com", PASSWORD))
                .andExpect(status().isCreated())
                .andExpect(cookie().exists("SessionToken"))
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andReturn().getResponse().getContentAsString();

        Map<String, Object> json = JsonPath.read(body, "$");
        assertEquals(Set.of("email"), json.keySet());
    }

    @Test
    @DisplayName("Creates exactly one user and one session, and the cookie works")
    void createsUserAndSession() throws Exception {
        long usersBefore = userRepository.count();
        long sessionsBefore = sessionRepository.count();

        MvcResult result = register(credentials("alice@example.com", PASSWORD))
                .andExpect(status().isCreated())
                .andReturn();

        assertEquals(usersBefore + 1, userRepository.count());
        assertEquals(sessionsBefore + 1, sessionRepository.count());

        Cookie cookie = result.getResponse().getCookie("SessionToken");
        mockMvc.perform(get("/api/me/profile").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andExpect(jsonPath("$.role").value("USER"));
    }

    @Test
    @DisplayName("Password is stored hashed, never as plaintext")
    void passwordStoredHashed() throws Exception {
        register(credentials("alice@example.com", PASSWORD))
                .andExpect(status().isCreated());

        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT * FROM email_auth");

        assertEquals(1, rows.size());
        Object hash = rows.get(0).get("password_hash");
        assertNotNull(hash, "No password hash stored");
        assertNotEquals(PASSWORD, hash.toString());
        for (Object value : rows.get(0).values()) {
            if (value != null) {
                assertFalse(value.toString().contains(PASSWORD),
                        "Plaintext password found in the stored credentials row");
            }
        }
    }

    @Test
    @DisplayName("Email is normalized to lowercase and can be used to log in")
    void emailIsNormalized() throws Exception {
        register(credentials("Alice@Example.com", PASSWORD))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value("alice@example.com"));

        loginAndGetCookie("alice@example.com", PASSWORD);
    }

    // --- Validation (400): every case must also create nothing ---

    @Test
    @DisplayName("Missing email returns 400 and creates nothing")
    void missingEmail_badRequest() throws Exception {
        assertRejected("""
            {"password": "%s"}
        """.formatted(PASSWORD), status().isBadRequest());
    }

    @Test
    @DisplayName("Blank email returns 400 and creates nothing")
    void blankEmail_badRequest() throws Exception {
        assertRejected(credentials("", PASSWORD), status().isBadRequest());
    }

    @Test
    @DisplayName("Invalid email format returns 400 and creates nothing")
    void invalidEmailFormat_badRequest() throws Exception {
        assertRejected(credentials("not-an-email", PASSWORD), status().isBadRequest());
    }

    @Test
    @DisplayName("Missing password returns 400 and creates nothing")
    void missingPassword_badRequest() throws Exception {
        assertRejected("""
            {"email": "alice@example.com"}
        """, status().isBadRequest());
    }

    @Test
    @DisplayName("Blank password returns 400 and creates nothing")
    void blankPassword_badRequest() throws Exception {
        assertRejected(credentials("alice@example.com", ""), status().isBadRequest());
    }

    @Test
    @DisplayName("Password shorter than 8 characters returns 400 and creates nothing")
    void tooShortPassword_badRequest() throws Exception {
        assertRejected(credentials("alice@example.com", "Abcd12!"), status().isBadRequest());   // 7 chars
    }

    @Test
    @DisplayName("Oversized password is rejected with a 4xx, not a 500, and creates nothing")
    void oversizedPassword_clientError() throws Exception {
        assertRejected(credentials("alice@example.com", "a".repeat(100_000)),
                status().is4xxClientError());
    }

    @Test
    @DisplayName("Malformed JSON returns 400 and creates nothing")
    void malformedJson_badRequest() throws Exception {
        assertRejected("{not json", status().isBadRequest());
    }

    // --- Duplicates ---

    @Test
    @DisplayName("Registering an existing email returns 409, creates nothing and leaves the account unchanged")
    void duplicateEmail_conflict() throws Exception {
        register(credentials("alice@example.com", PASSWORD)).andExpect(status().isCreated());

        assertRejected(credentials("alice@example.com", "OtherPassword456!"), status().isConflict());

        // The original account is untouched: old password works, the attacker's password doesn't.
        loginAndGetCookie("alice@example.com", PASSWORD);
        mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content(credentials("alice@example.com", "OtherPassword456!")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("An email that differs only by case is also a duplicate")
    void duplicateEmail_differentCase() throws Exception {
        register(credentials("alice@example.com", PASSWORD)).andExpect(status().isCreated());

        assertRejected(credentials("ALICE@example.com", PASSWORD), status().isConflict());
    }

    // --- Security ---

    @Test
    @DisplayName("A client cannot make itself admin by sending a role field")
    void role_cannotBeSetByClient() throws Exception {
        // Default assumption: unknown fields are ignored. If you reject them, expect 400
        // here instead and drop the checks below.
        MvcResult result = register("""
            {"email": "mallory@example.com", "password": "%s", "role": "ADMIN"}
        """.formatted(PASSWORD))
                .andExpect(status().isCreated())
                .andReturn();

        Cookie cookie = result.getResponse().getCookie("SessionToken");

        mockMvc.perform(get("/api/me/profile").cookie(cookie))
                .andExpect(jsonPath("$.role").value("USER"));
        mockMvc.perform(get("/api/users").cookie(cookie))
                .andExpect(status().isForbidden());
    }

    // =====================================================================
    // Helpers
    // =====================================================================

    private ResultActions register(String json) throws Exception {
        return mockMvc.perform(post("/api/users")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private static String credentials(String email, String password) {
        return """
            {"email": "%s", "password": "%s"}
        """.formatted(email, password);
    }

    /** Sends the request and asserts it was refused and nothing was created. */
    private void assertRejected(String json, ResultMatcher expectedStatus) throws Exception {
        long usersBefore = userRepository.count();
        long sessionsBefore = sessionRepository.count();

        register(json)
                .andExpect(expectedStatus)
                .andExpect(cookie().doesNotExist("SessionToken"));

        assertEquals(usersBefore, userRepository.count(), "A user was created by a rejected request");
        assertEquals(sessionsBefore, sessionRepository.count(), "A session was created by a rejected request");
    }
}