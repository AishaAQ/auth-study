package com.backend.auth.web.emailverification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import com.backend.auth.email.EmailMessage;

import jakarta.servlet.http.Cookie;

/**
 * POST /api/me/email-verification (request a code).
 * Order within the file: happy path -> unauthenticated -> rules -> delivery -> security.
 *
 * Statuses follow EmailVerificationService:
 *  - already verified        -> 409
 *  - account has no email    -> 409
 *  - inside resend cooldown  -> 429
 *
 * Emails are captured by RecordingEmailSender (the "outbox"), which is the EmailSender bean
 * in the test profile. Every refusal case also asserts that nothing was sent.
 *
 * Lockout (too many failed PUT attempts) is covered in EmailVerificationLockoutTest.
 */
@DisplayName("POST /api/me/email-verification (request a code)")
class RequestEmailVerificationTest extends BaseEmailVerificationTest {

    // --- Happy path ---

    @Test
    @DisplayName("Creates a code bound to the account email, returns 204 with no body, touches no sessions")
    void sendsCode_noContent() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        long sessionsBefore = sessionRepository.count();
        Instant before = Instant.now();

        String body = requestCode(cookie)
                .andExpect(status().isNoContent())
                .andExpect(cookie().doesNotExist(SESSION))
                .andReturn().getResponse().getContentAsString();
        Instant after = Instant.now();

        assertTrue(body.isEmpty(), "Request code should not return a body, but got: " + body);
        assertEquals(1, tokenRows().size());

        int length = authProperties.emailVerification().tokenLength();
        assertTrue(codeFor(ALICE).matches("\\d{" + length + "}"), "Code is not " + length + " digits");
        assertEquals(ALICE, tokenEmailFor(ALICE));

        Duration validity = authProperties.emailVerification().tokenValidity();
        Instant expiresAt = tokenExpiryFor(ALICE);
        assertFalse(expiresAt.isBefore(before.plus(validity).minusMillis(5)), "Expires too early");
        assertFalse(expiresAt.isAfter(after.plus(validity).plusMillis(5)), "Expires too late");

        assertEquals(sessionsBefore, sessionRepository.count());
        assertFalse(isVerified(ALICE), "Requesting a code must not verify the email");

        assertEquals(1, outbox.sent().size());
        EmailMessage email = outbox.sent().get(0);
        assertEquals(ALICE, email.to());
        assertTrue(email.body().contains(codeFor(ALICE)), "Email does not contain the stored code");
    }

    @Test
    @DisplayName("Resending after the cooldown replaces the old code with a single new row")
    void resendAfterCooldown_replacesOldToken() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        requestCode(cookie).andExpect(status().isNoContent());
        Instant firstExpiry = tokenExpiryFor(ALICE);

        backdateCooldown(ALICE);
        requestCode(cookie).andExpect(status().isNoContent());

        assertEquals(1, tokenRows().size());
        assertTrue(tokenExpiryFor(ALICE).isAfter(firstExpiry), "Token row was not replaced");
    }

    // --- Unauthenticated ---

    @Test
    @DisplayName("No cookie returns 401, creates no code and sends no email")
    void noCookie_unauthorized() throws Exception {
        registerAndGetCookie(ALICE, PASSWORD);

        mockMvc.perform(post(URL))
                .andExpect(status().isUnauthorized())
                .andExpect(cookie().doesNotExist(SESSION));

        assertEquals(0, tokenRows().size());
        assertEquals(0, outbox.sent().size());
    }

    // --- Rules ---

    @Test
    @DisplayName("Already verified returns 409, creates no code and sends no email")
    void alreadyVerified_conflict() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        Cookie fresh = verifyEmail(cookie, ALICE);   // sends one email while verifying
        outbox.reset();

        requestCode(fresh).andExpect(status().isConflict());

        assertEquals(0, tokenRows().size());
        assertEquals(0, outbox.sent().size());
    }

    @Test
    @DisplayName("Account with no email returns 409, creates no code and sends no email")
    void noEmailOnAccount_conflict() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        clearEmail(ALICE);   // simulates an account created another way

        requestCode(cookie).andExpect(status().isConflict());

        assertEquals(0, tokenRows().size());
        assertEquals(0, outbox.sent().size());
    }

    @Test
    @DisplayName("Second request inside the cooldown returns 429, leaves the existing code alone and sends no second email")
    void withinCooldown_tooManyRequests() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        requestCode(cookie).andExpect(status().isNoContent());
        List<Map<String, Object>> before = tokenRows();

        requestCode(cookie).andExpect(status().isTooManyRequests());

        assertEquals(before, tokenRows(), "Existing code changed during the cooldown");
        assertEquals(1, outbox.sent().size(), "A second email was sent during the cooldown");
    }

    // --- Delivery ---

    @Test
    @DisplayName("A resend emails the new code, not the old one")
    void resend_emailsNewCode() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        String firstCode = requestAndGetCode(cookie, ALICE);
        backdateCooldown(ALICE);
        String secondCode = requestAndGetCode(cookie, ALICE);

        assertEquals(2, outbox.sent().size());
        assertTrue(outbox.sent().get(1).body().contains(secondCode));
        assumeFalse(firstCode.equals(secondCode), "Same code drawn twice (1 in 10^n)");
        assertFalse(outbox.sent().get(1).body().contains(firstCode));
    }

    @Test
    @DisplayName("If sending fails, the request still returns 204 and the code stays valid")
    void mailOutage_stillNoContent() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
        outbox.failNextSend();

        requestCode(cookie).andExpect(status().isNoContent());

        assertEquals(0, outbox.sent().size());
        assertEquals(1, tokenCountFor(ALICE));
    }

    // --- Security ---

    @Test
    @DisplayName("The code never appears in the response body or headers")
    void codeNotInResponse() throws Exception {
        Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);

        MockHttpServletResponse response = requestCode(cookie)
                .andExpect(status().isNoContent())
                .andReturn().getResponse();
        String code = codeFor(ALICE);

        assertFalse(response.getContentAsString().contains(code), "Code leaked in body");
        for (String name : response.getHeaderNames()) {
            for (String value : response.getHeaders(name)) {
                assertFalse(value.contains(code), "Code leaked in header " + name);
            }
        }
    }

    @Test
    @DisplayName("Only the caller gets a code, and the only email goes to the caller")
    void onlyAffectsCaller() throws Exception {
        Cookie alice = registerAndGetCookie(ALICE, PASSWORD);
        registerAndGetCookie(BOB, PASSWORD);

        requestCode(alice).andExpect(status().isNoContent());

        assertEquals(1, tokenCountFor(ALICE));
        assertEquals(0, tokenCountFor(BOB));
        assertEquals(1, tokenRows().size());

        assertEquals(1, outbox.sent().size());
        assertEquals(ALICE, outbox.sent().get(0).to());
    }
}