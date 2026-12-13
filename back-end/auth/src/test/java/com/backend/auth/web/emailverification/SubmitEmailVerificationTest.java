package com.backend.auth.web.emailverification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import jakarta.servlet.http.Cookie;

/**
 * PUT /api/me/email-verification (submit a code).
 * Groups: Success -> Unauthenticated -> RejectedCodes -> Validation.
 *
 * Outcomes follow EmailVerificationService.Result as mapped by the controller:
 *  - VERIFIED         -> 204 + replacement session cookie, all old sessions ended
 *  - ALREADY_VERIFIED -> 204, no cookie, nothing touched (checked before the code is looked at)
 *  - WRONG_CODE       -> 400 {"code": "WRONG_CODE"}   (counts as a failed attempt)
 *  - NO_ACTIVE_CODE   -> 400 {"code": "NO_ACTIVE_CODE"} (never requested, expired, or email changed)
 *
 * Failed-attempt counting and lockout (429) are covered in EmailVerificationLockoutTest.
 *
 * ASSUMPTION: like change-password, a successful verification deletes ALL of the user's old
 * sessions and issues one new one (SessionService.resetSessions).
 */
@DisplayName("PUT /api/me/email-verification (submit a code)")
class SubmitEmailVerificationTest extends BaseEmailVerificationTest {

    @Nested
    @DisplayName("Success")
    class Success {

        @Test
        @DisplayName("Verifies the email, returns 204 with an empty body and a cookie, and deletes the code")
        void verifiesEmail() throws Exception {
            Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
            String code = requestAndGetCode(cookie, ALICE);

            String body = submitCode(cookie, code)
                    .andExpect(status().isNoContent())
                    .andExpect(cookie().exists(SESSION))
                    .andReturn().getResponse().getContentAsString();

            assertTrue(body.isEmpty(), "Verify should not return a body, but got: " + body);
            assertTrue(isVerified(ALICE));
            assertEquals(0, tokenRows().size(), "Used code was not deleted");
        }

        @Test
        @DisplayName("Ends all of the user's old sessions, issues one new one, and leaves other users alone")
        void rotatesSessions() throws Exception {
            Cookie aliceDevice1 = registerAndGetCookie(ALICE, PASSWORD);
            Cookie aliceDevice2 = loginAndGetCookie(ALICE, PASSWORD);
            Cookie bob = registerAndGetCookie(BOB, PASSWORD);
            String code = requestAndGetCode(aliceDevice1, ALICE);
            long before = sessionRepository.count();

            MvcResult result = submitCode(aliceDevice1, code)
                    .andExpect(status().isNoContent())
                    .andExpect(cookie().exists(SESSION))
                    .andReturn();
            Cookie fresh = result.getResponse().getCookie(SESSION);

            assertNotNull(fresh);
            assertNotEquals(aliceDevice1.getValue(), fresh.getValue());
            assertNotEquals(aliceDevice2.getValue(), fresh.getValue());

            // two of Alice's sessions removed, one new one added
            assertEquals(before - 2 + 1, sessionRepository.count());
            assertTrue(sessionRepository.findBySessionToken(aliceDevice1.getValue()).isEmpty());
            assertTrue(sessionRepository.findBySessionToken(aliceDevice2.getValue()).isEmpty());
            assertTrue(sessionRepository.findBySessionToken(fresh.getValue()).isPresent());
            assertTrue(sessionRepository.findBySessionToken(bob.getValue()).isPresent());

            mockMvc.perform(get("/api/me/profile").cookie(aliceDevice1)).andExpect(status().isUnauthorized());
            mockMvc.perform(get("/api/me/profile").cookie(aliceDevice2)).andExpect(status().isUnauthorized());
            mockMvc.perform(get("/api/me/profile").cookie(fresh)).andExpect(status().isOk());
        }
    }

    @Nested
    @DisplayName("Unauthenticated")
    class Unauthenticated {

        @Test
        @DisplayName("No cookie returns 401")
        void noCookie_unauthorized() throws Exception {
            mockMvc.perform(put(URL)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body("12345678")))
                    .andExpect(status().isUnauthorized())
                    .andExpect(cookie().doesNotExist(SESSION));
        }

        @Test
        @DisplayName("No cookie with an invalid body still returns 401, not 400")
        void noCookie_invalidBody_unauthorized() throws Exception {
            mockMvc.perform(put(URL)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("No cookie with the correct code returns 401 and does not consume the code")
        void noCookie_doesNotConsumeCode() throws Exception {
            Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
            String code = requestAndGetCode(cookie, ALICE);

            mockMvc.perform(put(URL)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body(code)))
                    .andExpect(status().isUnauthorized());

            assertEquals(1, tokenCountFor(ALICE));
            assertFalse(isVerified(ALICE));
        }
    }

    @Nested
    @DisplayName("Rejected codes")
    class RejectedCodes {

        @Test
        @DisplayName("Wrong code returns 400 WRONG_CODE and nothing changes")
        void wrongCode_badRequest() throws Exception {
            Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
            String code = requestAndGetCode(cookie, ALICE);

            assertRejected(cookie, ALICE, body(wrongCodeFor(code)), status().isBadRequest());

            submitCode(cookie, wrongCodeFor(code))
                    .andExpect(jsonPath("$.code").value("WRONG_CODE"))
                    .andExpect(jsonPath("$.error").value("Incorrect token"));
        }

        @Test
        @DisplayName("Wrong code response does not leak the real code")
        void wrongCode_doesNotLeakRealCode() throws Exception {
            Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
            String code = requestAndGetCode(cookie, ALICE);

            String response = submitCode(cookie, wrongCodeFor(code))
                    .andExpect(status().isBadRequest())
                    .andReturn().getResponse().getContentAsString();

            assertFalse(response.contains(code), "Real code found in the error response");
        }

        @Test
        @DisplayName("Never requested a code returns 400 NO_ACTIVE_CODE and nothing changes")
        void neverRequested_noActiveCode() throws Exception {
            Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);

            assertRejected(cookie, ALICE, body("12345678"), status().isBadRequest());

            submitCode(cookie, "12345678")
                    .andExpect(jsonPath("$.code").value("NO_ACTIVE_CODE"))
                    .andExpect(jsonPath("$.error").value("No active token. Request a new one."));
        }

        @Test
        @DisplayName("Expired code returns 400 NO_ACTIVE_CODE, even if correct, and the row is deleted")
        void expiredCode_noActiveCode() throws Exception {
            Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
            String code = requestAndGetCode(cookie, ALICE);
            expireToken(ALICE);

            submitCode(cookie, code)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("NO_ACTIVE_CODE"))
                    .andExpect(cookie().doesNotExist(SESSION));

            assertEquals(0, tokenRows().size(), "Expired code was not deleted");
            assertFalse(isVerified(ALICE));
        }

        @Test
        @DisplayName("Email changed after the code was requested returns 400 NO_ACTIVE_CODE and the row is deleted")
        void emailChangedAfterRequest_noActiveCode() throws Exception {
            Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
            String code = requestAndGetCode(cookie, ALICE);
            changeEmail(ALICE, "alice2@example.com");

            submitCode(cookie, code)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("NO_ACTIVE_CODE"))
                    .andExpect(cookie().doesNotExist(SESSION));

            assertEquals(0, tokenRows().size(), "Code for the old email was not deleted");
            assertFalse(isVerified("alice2@example.com"));
        }

        @Test
        @DisplayName("Already verified returns 204 as a no-op: no cookie, sessions untouched, even for a used or wrong code")
        void alreadyVerified_isNoOp() throws Exception {
            Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
            String usedCode = requestAndGetCode(cookie, ALICE);
            Cookie fresh = submitCode(cookie, usedCode)
                    .andExpect(status().isNoContent())
                    .andReturn().getResponse().getCookie(SESSION);
            long sessionsBefore = sessionRepository.count();

            submitCode(fresh, usedCode)
                    .andExpect(status().isNoContent())
                    .andExpect(cookie().doesNotExist(SESSION));
            submitCode(fresh, wrongCodeFor(usedCode))
                    .andExpect(status().isNoContent())
                    .andExpect(cookie().doesNotExist(SESSION));

            assertEquals(sessionsBefore, sessionRepository.count());
            mockMvc.perform(get("/api/me/profile").cookie(fresh)).andExpect(status().isOk());
        }

        @Test
        @DisplayName("Another user's code is a wrong code and does not verify either account")
        void otherUsersCode_wrongCode() throws Exception {
            Cookie alice = registerAndGetCookie(ALICE, PASSWORD);
            Cookie bob = registerAndGetCookie(BOB, PASSWORD);
            String aliceCode = requestAndGetCode(alice, ALICE);
            String bobCode = requestAndGetCode(bob, BOB);
            Assumptions.assumeFalse(aliceCode.equals(bobCode), "Both users drew the same code (1 in 10^n)");

            assertRejected(bob, BOB, body(aliceCode), status().isBadRequest());

            assertFalse(isVerified(ALICE));
            assertEquals(1, tokenCountFor(ALICE), "Alice's code was consumed by Bob");
        }

        @Test
        @DisplayName("Another user's code with no code of your own returns 400 NO_ACTIVE_CODE")
        void otherUsersCode_noActiveCode() throws Exception {
            Cookie alice = registerAndGetCookie(ALICE, PASSWORD);
            Cookie bob = registerAndGetCookie(BOB, PASSWORD);
            String aliceCode = requestAndGetCode(alice, ALICE);

            submitCode(bob, aliceCode)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("NO_ACTIVE_CODE"))
                    .andExpect(cookie().doesNotExist(SESSION));

            assertFalse(isVerified(BOB));
            assertFalse(isVerified(ALICE));
            assertEquals(1, tokenCountFor(ALICE));
        }
    }

    @Nested
    @DisplayName("Validation (400): every case must also change nothing and not count as an attempt")
    class Validation {

        @ParameterizedTest(name = "[{index}] {0}")
        @DisplayName("Invalid token field returns 400")
        @ValueSource(strings = {
                "{}",                                  // missing
                "{\"token\": null}",                   // null
                "{\"token\": \"\"}",                   // empty
                "{\"token\": \"        \"}",           // blank
                "{\"token\": \"1234567\"}",            // 7 digits
                "{\"token\": \"123456789\"}",          // 9 digits
                "{\"token\": \"1234567a\"}",           // non-numeric
                "{\"token\": \" 1234567\"}",           // padded
                "{\"token\": \"1234 567\"}"            // inner space
        })
        void invalidToken_badRequest(String json) throws Exception {
            Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
            requestAndGetCode(cookie, ALICE);

            assertRejected(cookie, ALICE, json, status().isBadRequest());

            assertEquals(0, failedAttempts(ALICE), "Validation failure was counted as an attempt");
        }

        @Test
        @DisplayName("Empty request body returns 400")
        void emptyBody_badRequest() throws Exception {
            Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
            requestAndGetCode(cookie, ALICE);

            assertRejected(cookie, ALICE, "", status().isBadRequest());
        }

        @Test
        @DisplayName("Malformed JSON returns 400")
        void malformedJson_badRequest() throws Exception {
            Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
            requestAndGetCode(cookie, ALICE);

            assertRejected(cookie, ALICE, "{not json", status().isBadRequest());
        }

        @Test
        @DisplayName("Oversized token is rejected with a 4xx, not a 500")
        void oversizedToken_clientError() throws Exception {
            Cookie cookie = registerAndGetCookie(ALICE, PASSWORD);
            requestAndGetCode(cookie, ALICE);

            assertRejected(cookie, ALICE, body("1".repeat(100_000)), status().is4xxClientError());

            assertEquals(0, failedAttempts(ALICE));
        }
    }
}