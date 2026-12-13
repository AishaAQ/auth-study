package com.backend.auth.web.emailverification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;

import com.backend.auth.BaseIntegrationTest;
import com.backend.auth.config.AuthProperties;
import com.backend.auth.model.User;
import com.backend.auth.repo.EmailAuthRepository;

import jakarta.servlet.http.Cookie;

/**
 * Shared helpers for the email verification tests. Contains no tests.
 *
 * Assumes BaseIntegrationTest provides: mockMvc, jdbcTemplate, sessionRepository, userRepository,
 * registerAndGetCookie, loginAndGetCookie.
 *
 * Time is never slept on: the service calls Instant.now(), so tests move the clock by
 * rewriting timestamps in the database (backdate... / expireToken).
 *
 * The user table is read and written through repositories (its mapping is known:
 * User -> auth_user, emailVerifiedAt, email). Only the token and rate-limit tables still use
 * raw SQL, because their entities aren't visible from here. If those queries fail, see the
 * "Schema names" block below.
 */
abstract class BaseEmailVerificationTest extends BaseIntegrationTest {

    protected static final String ALICE = "alice@example.com";
    protected static final String BOB = "bob@example.com";
    protected static final String PASSWORD = "Password123!";

    protected static final String URL = "/api/me/email-verification";
    protected static final String SESSION = "SessionToken";

    // --- Schema names for the two tables read with raw SQL: the ONLY place to fix ---
    // Spring Boot's default naming turns EmailVerificationToken into email_verification_token
    // and EmailVerificationRateLimit into email_verification_rate_limit. Column names below are
    // the same default conversion of the entity field names (expiresAt -> expires_at, etc.).
    private static final String TOKENS = "email_verification_token";
    private static final String LIMITS = "email_verification_rate_limit";

    @Autowired
    protected AuthProperties authProperties;

    @Autowired
    protected EmailAuthRepository emailAuthRepository;

    // =====================================================================
    // Requests
    // =====================================================================

    protected ResultActions requestCode(Cookie cookie) throws Exception {
        return mockMvc.perform(post(URL).cookie(cookie));
    }

    protected ResultActions submitCode(Cookie cookie, String token) throws Exception {
        return submitRaw(cookie, body(token));
    }

    protected ResultActions submitRaw(Cookie cookie, String json) throws Exception {
        return mockMvc.perform(put(URL)
                .cookie(cookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    protected static String body(String token) {
        return """
            {"token": "%s"}
        """.formatted(token);
    }

    // =====================================================================
    // Flows
    // =====================================================================

    /** POST, then reads the freshly stored code from the database. */
    protected String requestAndGetCode(Cookie cookie, String email) throws Exception {
        requestCode(cookie).andExpect(status().isNoContent());
        return codeFor(email);
    }

    /** Full happy path. Returns the replacement session cookie. */
    protected Cookie verifyEmail(Cookie cookie, String email) throws Exception {
        String code = requestAndGetCode(cookie, email);
        MvcResult result = submitCode(cookie, code)
                .andExpect(status().isNoContent())
                .andExpect(cookie().exists(SESSION))
                .andReturn();
        return result.getResponse().getCookie(SESSION);
    }

    /** Submits maxAttempts wrong codes (all must be 400). Returns the real code. */
    protected String lockOut(Cookie cookie, String email) throws Exception {
        String real = requestAndGetCode(cookie, email);
        submitWrongCodes(cookie, real, authProperties.emailVerification().maxAttempts());
        return real;
    }

    protected void submitWrongCodes(Cookie cookie, String real, int times) throws Exception {
        for (int i = 0; i < times; i++) {
            submitCode(cookie, wrongCodeFor(real)).andExpect(status().isBadRequest());
        }
    }

    /** Always differs from the real code, so there is no 1-in-10^n flake. */
    protected static String wrongCodeFor(String real) {
        char last = real.charAt(real.length() - 1);
        char next = (char) ('0' + ((last - '0') + 1) % 10);
        return real.substring(0, real.length() - 1) + next;
    }

    // =====================================================================
    // Reads: user table (through repositories, no SQL)
    // =====================================================================

    protected UUID userId(String email) {
        return emailAuthRepository.findByUserEmail(email)
                .orElseThrow(() -> new AssertionError("No user with email " + email))
                .getUserId();
    }

    protected boolean isVerified(String email) {
        return userRepository.findById(userId(email))
                .orElseThrow()
                .isEmailVerified();
    }

    // =====================================================================
    // Reads: token and rate-limit tables (raw SQL)
    // =====================================================================

    protected String codeFor(String email) {
        return jdbcTemplate.queryForObject(
                "SELECT token FROM " + TOKENS + " WHERE user_id = ?", String.class, userId(email));
    }

    protected String tokenEmailFor(String email) {
        return jdbcTemplate.queryForObject(
                "SELECT email FROM " + TOKENS + " WHERE user_id = ?", String.class, userId(email));
    }

    protected Instant tokenExpiryFor(String email) {
        return jdbcTemplate.queryForObject(
                "SELECT expires_at FROM " + TOKENS + " WHERE user_id = ?", Timestamp.class, userId(email)).toInstant();
    }

    protected List<Map<String, Object>> tokenRows() {
        return jdbcTemplate.queryForList("SELECT * FROM " + TOKENS);
    }

    protected long tokenCountFor(String email) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + TOKENS + " WHERE user_id = ?", Long.class, userId(email));
    }

    protected int failedAttempts(String email) {
        return jdbcTemplate.queryForObject(
                "SELECT failed_attempt_count FROM " + LIMITS + " WHERE user_id = ?", Integer.class, userId(email));
    }

    // =====================================================================
    // Writes: "time travel" (raw SQL on the token and rate-limit tables)
    // =====================================================================

    protected void expireToken(String email) {
        jdbcTemplate.update("UPDATE " + TOKENS + " SET expires_at = ? WHERE user_id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofMinutes(1))), userId(email));
    }

    /** Moves last_requested_at far enough back that the resend cooldown has passed. */
    protected void backdateCooldown(String email) {
        Duration ago = authProperties.emailVerification().resendCooldown().plusSeconds(1);
        jdbcTemplate.update("UPDATE " + LIMITS + " SET last_requested_at = ? WHERE user_id = ?",
                Timestamp.from(Instant.now().minus(ago)), userId(email));
    }

    /** Moves window_start far enough back that the attempt window has elapsed. */
    protected void backdateAttemptWindow(String email) {
        Duration ago = authProperties.emailVerification().attemptWindow().plusSeconds(1);
        jdbcTemplate.update("UPDATE " + LIMITS + " SET window_start = ? WHERE user_id = ?",
                Timestamp.from(Instant.now().minus(ago)), userId(email));
    }

    // =====================================================================
    // Writes: account tweaks (through the repository, no SQL)
    // =====================================================================

    protected void changeEmail(String from, String to) {
        User user = userRepository.findById(userId(from)).orElseThrow();
        user.setEmail(to);
        userRepository.save(user);
    }

    protected void clearEmail(String email) {
        User user = userRepository.findById(userId(email)).orElseThrow();
        user.setEmail(null);
        userRepository.save(user);
    }

    // =====================================================================
    // Shared assertion
    // =====================================================================

    /**
     * PUT with the given body and assert it was refused and changed nothing:
     * no new cookie, same sessions, token rows untouched, still unverified, and the
     * caller's session still works.
     *
     * Not for cases where the token row is deliberately deleted (expired, email changed)
     * and not for failed-attempt counting, which wrong codes legitimately change.
     */
    protected void assertRejected(Cookie cookie, String email, String json, ResultMatcher expectedStatus)
            throws Exception {
        long sessionsBefore = sessionRepository.count();
        List<Map<String, Object>> tokensBefore = tokenRows();

        submitRaw(cookie, json)
                .andExpect(expectedStatus)
                .andExpect(cookie().doesNotExist(SESSION));

        assertEquals(sessionsBefore, sessionRepository.count(), "Sessions changed after a rejected request");
        assertEquals(tokensBefore, tokenRows(), "Token rows changed after a rejected request");
        assertFalse(isVerified(email), "Email became verified after a rejected request");

        mockMvc.perform(get("/api/me/profile").cookie(cookie)).andExpect(status().isOk());
    }
}