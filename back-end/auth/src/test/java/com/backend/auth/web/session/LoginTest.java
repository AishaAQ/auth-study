package com.backend.auth.web.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import com.backend.auth.BaseIntegrationTest;

import jakarta.servlet.http.Cookie;

// =====================================================================
// POST /api/auth/sessions  (login)
// =====================================================================

@DisplayName("POST /api/auth/sessions (login)")
class LoginTest extends BaseIntegrationTest {

    // --- Happy path ---

    @Test
    @DisplayName("Valid credentials return 200 and a working SessionToken cookie")
    void validCredentials_setsWorkingCookie() throws Exception {
        registerAndGetCookie("alice@example.com", "Password123!");

        Cookie loginCookie = loginAndGetCookie("alice@example.com", "Password123!");

        mockMvc.perform(get("/api/me/profile").cookie(loginCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("alice@example.com"));
    }
    
    @Test
    @DisplayName("Successful login creates exactly one session owned by that user")
    void createsSessionForUser() throws Exception {
        registerAndGetCookie("alice@example.com", "Password123!");
        long before = sessionRepository.count();

        Cookie cookie = loginAndGetCookie("alice@example.com", "Password123!");

        assertEquals(before + 1, sessionRepository.count());
        mockMvc.perform(get("/api/me/profile").cookie(cookie))
                .andExpect(jsonPath("$.email").value("alice@example.com"));
    }
    
    @Test
    @DisplayName("Logging in does not end the user's other sessions")
    void login_keepsOtherSessionsAlive() throws Exception {
        Cookie first = registerAndGetCookie("alice@example.com", "Password123!");
        loginAndGetCookie("alice@example.com", "Password123!");

        mockMvc.perform(get("/api/me/profile").cookie(first))
                .andExpect(status().isOk());
    }
    
    @Test
    @DisplayName("Email is matched case-insensitively")   // only if you decide this is the behavior
    void emailCaseInsensitive() throws Exception {
        registerAndGetCookie("alice@example.com", "Password123!");

        mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "Alice@Example.com", "password": "Password123!"}
                """))
                .andExpect(status().isOk());
    }
    
    @Test
    @DisplayName("Password comparison is case-sensitive")
    void wrongCasePassword_unauthorized() throws Exception {
        registerAndGetCookie("alice@example.com", "Password123!");

        mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "alice@example.com", "password": "password123!"}
                """))
                .andExpect(status().isUnauthorized())
                .andExpect(cookie().doesNotExist("SessionToken"));
    }
    
    @Test
    @DisplayName("Successful login returns an empty body; the token is only in the cookie")
    void successBody_isEmpty() throws Exception {
        registerAndGetCookie("alice@example.com", "Password123!");

        MvcResult result = mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "alice@example.com", "password": "Password123!"}
                """))
                .andExpect(status().isOk())
                .andExpect(cookie().exists("SessionToken"))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        String token = result.getResponse().getCookie("SessionToken").getValue();

        assertTrue(body.isEmpty(), "Login should not return a body, but got: " + body);
        assertFalse(body.contains(token), "Session token must only be in the cookie");
    }

    // --- Bad credentials ---

    @Test
    @DisplayName("Wrong password returns 401, sets no cookie and creates no session")
    void wrongPassword_unauthorized() throws Exception {
        registerAndGetCookie("alice@example.com", "Password123!");
        long before = sessionRepository.count();

        mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "alice@example.com", "password": "WrongPassword!"}
                """))
                .andExpect(status().isUnauthorized())
                .andExpect(cookie().doesNotExist("SessionToken"));

        assertEquals(before, sessionRepository.count());
    }

    @Test
    @DisplayName("Unknown email returns 401, sets no cookie and creates no session")
    void unknownEmail_unauthorized() throws Exception {
        long before = sessionRepository.count();

        mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "ghost@example.com", "password": "Password123!"}
                """))
                .andExpect(status().isUnauthorized())
                .andExpect(cookie().doesNotExist("SessionToken"));

        assertEquals(before, sessionRepository.count());
    }
    
    // --- Validation ---
    
    @Test
    @DisplayName("Missing email returns 400")
    void missingEmail_badRequest() throws Exception {
        mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"password": "Password123!"}
                """))
                .andExpect(status().isBadRequest())
                .andExpect(cookie().doesNotExist("SessionToken"));
    }
    
    @Test
    @DisplayName("Missing password returns 400")
    void missingPassword_badRequest() throws Exception {
        mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "alice@example.com"}
                """))
                .andExpect(status().isBadRequest())
                .andExpect(cookie().doesNotExist("SessionToken"));
    }
    
    @Test
    @DisplayName("Blank email returns 400")
    void blankEmail_badRequest() throws Exception {
        mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "", "password": "Password123!"}
                """))
                .andExpect(status().isBadRequest())
        		.andExpect(cookie().doesNotExist("SessionToken"));
    }

    @Test
    @DisplayName("Blank password returns 400")
    void blankPassword_badRequest() throws Exception {
        mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "alice@example.com", "password": ""}
                """))
                .andExpect(status().isBadRequest())
                .andExpect(cookie().doesNotExist("SessionToken"));
    }
    
    @Test
    @DisplayName("Malformed JSON returns 400")
    void malformedJson_badRequest() throws Exception {
        mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(cookie().doesNotExist("SessionToken"));
    }
    
    @Test
    @DisplayName("Oversized password is rejected with a 4xx, not a 500")
    void oversizedPassword_clientError() throws Exception {
        mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "alice@example.com", "password": "%s"}
                """.formatted("a".repeat(100_000))))
                .andExpect(status().is4xxClientError())
                .andExpect(cookie().doesNotExist("SessionToken"));
    }

    // --- Security ---

    @Test
    @DisplayName("Unknown email and wrong password return identical bodies (no user enumeration)")
    void noUserEnumeration() throws Exception {
        registerAndGetCookie("alice@example.com", "Password123!");

        MvcResult wrongPassword = mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "alice@example.com", "password": "WrongPassword!"}
                """))
                .andExpect(status().isUnauthorized())
                .andReturn();

        MvcResult unknownEmail = mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "ghost@example.com", "password": "WrongPassword!"}
                """))
                .andExpect(status().isUnauthorized())
                .andReturn();

        assertEquals(
                wrongPassword.getResponse().getContentAsString(),
                unknownEmail.getResponse().getContentAsString());
    }
    
    @Test
    @DisplayName("Different users logging in get their own identity")
    void differentUsers_getOwnIdentity() throws Exception {
        registerAndGetCookie("alice@example.com", "Password123!");
        registerAndGetCookie("bob@example.com", "Password123!");

        Cookie alice = loginAndGetCookie("alice@example.com", "Password123!");
        Cookie bob = loginAndGetCookie("bob@example.com", "Password123!");

        mockMvc.perform(get("/api/me/profile").cookie(alice))
                .andExpect(jsonPath("$.email").value("alice@example.com"));
        mockMvc.perform(get("/api/me/profile").cookie(bob))
                .andExpect(jsonPath("$.email").value("bob@example.com"));
    }
}
