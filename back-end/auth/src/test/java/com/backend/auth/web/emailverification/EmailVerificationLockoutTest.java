package com.backend.auth.web.emailverification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.http.Cookie;

/**
 * Failed-attempt counting and lockout, across POST and PUT /api/me/email-verification.
 * Order within the file: counting -> lockout -> recovery.
 *
 * Limits come from AuthProperties (maxAttempts, attemptWindow, resendCooldown), not hardcoded.
 *
 * Rules under test (EmailVerificationService):
 *  - only WRONG_CODE counts; validation errors, expired and email-mismatched codes do not
 *  - once failedAttemptCount >= maxAttempts, BOTH endpoints return 429 until the window elapses,
 *    even for the correct code
 *  - requesting a new code does not reset the counter
 *  - a successful verification or an elapsed window resets it
 *
 * ASSUMPTION: the 429 response carries a Retry-After header in seconds.
 */
@DisplayName("Email verification: attempt limiting and lockout")
class EmailVerificationLockoutTest extends BaseEmailVerificationTest {

    // --- Counting ---

    @Test
    @DisplayName("Each wrong code increments the failed-attempt counter")
    void wrongCode_incrementsCounter() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        String code = requestAndGetCode(cookie, ALICE);

        submitWrongCodes(cookie, code, 2);

        assertEquals(2, failedAttempts(ALICE));
    }

    @Test
    @DisplayName("A validation error does not count as an attempt")
    void validationError_doesNotCount() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        requestAndGetCode(cookie, ALICE);

        submitRaw(cookie, body("not-a-code")).andExpect(status().isBadRequest());
        submitRaw(cookie, "{}").andExpect(status().isBadRequest());

        assertEquals(0, failedAttempts(ALICE));
    }

    @Test
    @DisplayName("An expired code does not count as an attempt")
    void expiredCode_doesNotCount() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        String code = requestAndGetCode(cookie, ALICE);
        expireToken(ALICE);

        submitCode(cookie, code).andExpect(status().isBadRequest());

        assertEquals(0, failedAttempts(ALICE));
    }

    // --- Lockout ---

    @Test
    @DisplayName("After max failed attempts, even the correct code returns 429 with a Retry-After")
    void maxAttemptsReached_putTooManyRequests() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        String code = lockOut(cookie, ALICE);
        long sessionsBefore = sessionRepository.count();
        List<Map<String, Object>> tokensBefore = tokenRows();

        MockHttpServletResponse response = submitCode(cookie, code)
                .andExpect(status().isTooManyRequests())
                .andExpect(cookie().doesNotExist(SESSION))
                .andReturn().getResponse();

        long retryAfter = Long.parseLong(response.getHeader("Retry-After"));
        long windowSeconds = authProperties.emailVerification().attemptWindow().getSeconds();
        assertTrue(retryAfter > 0 && retryAfter <= windowSeconds,
                "Retry-After " + retryAfter + " is outside (0, " + windowSeconds + "]");

        assertFalse(isVerified(ALICE));
        assertEquals(sessionsBefore, sessionRepository.count());
        assertEquals(tokensBefore, tokenRows());
    }

    @Test
    @DisplayName("While locked out, requesting a new code also returns 429 (cooldown already passed)")
    void lockedOut_postAlsoTooManyRequests() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        lockOut(cookie, ALICE);
        backdateCooldown(ALICE); // so the cooldown can't be the reason for the 429
        outbox.reset();
        List<Map<String, Object>> tokensBefore = tokenRows();

        requestCode(cookie).andExpect(status().isTooManyRequests());

        assertEquals(tokensBefore, tokenRows(), "A new code was issued during lockout");
        assertEquals(0, outbox.sent().size(), "An email was sent during lockout");
    }

    @Test
    @DisplayName("Requesting a new code does not reset the failed-attempt counter")
    void requestingNewCode_doesNotResetCounter() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        String code = requestAndGetCode(cookie, ALICE);
        submitWrongCodes(cookie, code, 2);
        backdateCooldown(ALICE);

        requestCode(cookie).andExpect(status().isNoContent());

        assertEquals(2, failedAttempts(ALICE));
    }

    @Test
    @DisplayName("Lockout is per user")
    void lockout_isPerUser() throws Exception {
        Cookie alice = registerAndGetCookie(ALICE, PASSWORD);
        Cookie bob = registerAndGetCookie(BOB, PASSWORD);
        lockOut(alice, ALICE);

        verifyEmail(bob, BOB);

        assertTrue(isVerified(BOB));
        assertFalse(isVerified(ALICE));
    }

    // --- Recovery ---

    @Test
    @DisplayName("Once the attempt window has elapsed the counter resets and the correct code works")
    void afterWindowElapses_correctCodeWorks() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        String code = lockOut(cookie, ALICE);
        submitCode(cookie, code).andExpect(status().isTooManyRequests());

        backdateAttemptWindow(ALICE);

        submitCode(cookie, code)
                .andExpect(status().isNoContent())
                .andExpect(cookie().exists(SESSION));
        assertTrue(isVerified(ALICE));
    }

    @Test
    @DisplayName("A successful verification resets the failed-attempt counter")
    void successfulVerification_resetsCounter() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        String code = requestAndGetCode(cookie, ALICE);
        submitWrongCodes(cookie, code, 2);

        submitCode(cookie, code).andExpect(status().isNoContent());

        assertTrue(isVerified(ALICE));
        assertEquals(0, failedAttempts(ALICE));
    }
}