package com.backend.auth.web.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import com.backend.auth.BaseIntegrationTest;

import jakarta.servlet.http.Cookie;

@DisplayName("Session revocation")
class SessionRevocationTest extends BaseIntegrationTest {
	
    // =====================================================================
    // DELETE /api/auth/sessions/current  (logout)
    // =====================================================================
    @Nested
    @DisplayName("DELETE /api/auth/sessions/current (logout)")
    class Logout {

    	@Test
    	@DisplayName("Valid session returns 204, clears cookie, empty body, and invalidates it server-side")
    	void validSession_invalidatesCookie() throws Exception {
    	    Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

    	    String body = mockMvc.perform(delete("/api/auth/sessions/current").cookie(cookie))
    	            .andExpect(status().isNoContent())
    	            .andExpect(cookie().maxAge("SessionToken", 0))
    	            .andReturn().getResponse().getContentAsString();

    	    assertTrue(body.isEmpty());

    	    mockMvc.perform(get("/api/me/profile").cookie(cookie))
    	            .andExpect(status().isUnauthorized());
    	}
        
        @Test
        @DisplayName("Logout deletes only the current session row; other devices and users are untouched")
        void deletesOnlyCurrentSession() throws Exception {
            Cookie aliceDevice1 = registerAndGetCookie("alice@example.com", "Password123!");
            Cookie aliceDevice2 = loginAndGetCookie("alice@example.com", "Password123!");
            Cookie bob = registerAndGetCookie("bob@example.com", "Password123!");
            long before = sessionRepository.count();

            mockMvc.perform(delete("/api/auth/sessions/current").cookie(aliceDevice1))
                    .andExpect(status().isNoContent());

            assertEquals(before - 1, sessionRepository.count());
            assertTrue(sessionRepository.findBySessionToken(aliceDevice1.getValue()).isEmpty());
            assertTrue(sessionRepository.findBySessionToken(aliceDevice2.getValue()).isPresent());
            assertTrue(sessionRepository.findBySessionToken(bob.getValue()).isPresent());
        }

        @Test
        @DisplayName("No cookie returns 401")
        void noCookie_unauthorized() throws Exception {
            mockMvc.perform(delete("/api/auth/sessions/current"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Logging out twice with the same cookie returns 401 the second time")
        void twice_secondIsUnauthorized() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            mockMvc.perform(delete("/api/auth/sessions/current").cookie(cookie))
                    .andExpect(status().isNoContent());

            mockMvc.perform(delete("/api/auth/sessions/current").cookie(cookie))
                    .andExpect(status().isUnauthorized());
        }

    }

    // =====================================================================
    // DELETE /api/auth/sessions  (revoke all)
    // =====================================================================
    @Nested
    @DisplayName("DELETE /api/auth/sessions (revoke all)")
    class RevokeAll {

    	@Test
    	@DisplayName("Logs out every active device for the user, clears the cookie, empty body")
    	void revokesAllDevices() throws Exception {
    	    Cookie device1 = registerAndGetCookie("bob@example.com", "Password123!");
    	    Cookie device2 = loginAndGetCookie("bob@example.com", "Password123!");

    	    String body = mockMvc.perform(delete("/api/auth/sessions").cookie(device1))
    	            .andExpect(status().isNoContent())
    	            .andExpect(cookie().maxAge("SessionToken", 0))
    	            .andReturn().getResponse().getContentAsString();

    	    assertTrue(body.isEmpty());

    	    mockMvc.perform(get("/api/me/profile").cookie(device1)).andExpect(status().isUnauthorized());
    	    mockMvc.perform(get("/api/me/profile").cookie(device2)).andExpect(status().isUnauthorized());
    	}

        @Test
        @DisplayName("No cookie returns 401")
        void noCookie_unauthorized() throws Exception {
            mockMvc.perform(delete("/api/auth/sessions"))
                    .andExpect(status().isUnauthorized());
        }
        
        @Test
        @DisplayName("Deletes all of the caller's sessions and no one else's")
        void revokesOnlyCallersSessions() throws Exception {
            Cookie aliceDevice1 = registerAndGetCookie("alice@example.com", "Password123!");
            Cookie aliceDevice2 = loginAndGetCookie("alice@example.com", "Password123!");
            Cookie aliceDevice3 = loginAndGetCookie("alice@example.com", "Password123!");
            Cookie bobDevice1 = registerAndGetCookie("bob@example.com", "Password123!");
            Cookie bobDevice2 = loginAndGetCookie("bob@example.com", "Password123!");
            long before = sessionRepository.count();

            mockMvc.perform(delete("/api/auth/sessions").cookie(aliceDevice2))
                    .andExpect(status().isNoContent());

            assertEquals(before - 3, sessionRepository.count());
            assertTrue(sessionRepository.findBySessionToken(aliceDevice1.getValue()).isEmpty());
            assertTrue(sessionRepository.findBySessionToken(aliceDevice2.getValue()).isEmpty());
            assertTrue(sessionRepository.findBySessionToken(aliceDevice3.getValue()).isEmpty());
            assertTrue(sessionRepository.findBySessionToken(bobDevice1.getValue()).isPresent());
            assertTrue(sessionRepository.findBySessionToken(bobDevice2.getValue()).isPresent());
        }
        
    }

    // =====================================================================
    // DELETE /api/auth/sessions/{sessionId}  (revoke by ID)
    // =====================================================================
    @Nested
    @DisplayName("DELETE /api/auth/sessions/{sessionId} (revoke by ID)")
    class RevokeById {

    	// --- Happy path ---
    	
    	@Test
    	@DisplayName("Deletes only the target session; cookie is untouched and other sessions survive")
    	void revokesOnlyTargetSession() throws Exception {
    	    Cookie target = registerAndGetCookie("alice@example.com", "Password123!");
    	    Cookie caller = loginAndGetCookie("alice@example.com", "Password123!");
    	    Cookie bystander = loginAndGetCookie("alice@example.com", "Password123!");
    	    long before = sessionRepository.count();

    	    String body = mockMvc.perform(
    	            delete("/api/auth/sessions/" + sessionIdFor(target)).cookie(caller))
    	            .andExpect(status().isNoContent())
    	            .andExpect(cookie().doesNotExist("SessionToken"))
    	            .andReturn().getResponse().getContentAsString();

    	    assertTrue(body.isEmpty());
    	    assertEquals(before - 1, sessionRepository.count());
    	    assertTrue(sessionRepository.findBySessionToken(target.getValue()).isEmpty());
    	    assertTrue(sessionRepository.findBySessionToken(caller.getValue()).isPresent());
    	    assertTrue(sessionRepository.findBySessionToken(bystander.getValue()).isPresent());
    	}
    	
        @Test
        @DisplayName("Deleting the current session by ID returns 204 and clears the cookie")
        void currentSession_clearsCookie() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");

            mockMvc.perform(delete("/api/auth/sessions/" + sessionIdFor(cookie)).cookie(cookie))
                    .andExpect(status().isNoContent())
                    .andExpect(cookie().maxAge("SessionToken", 0));

            mockMvc.perform(get("/api/me/profile").cookie(cookie))
                    .andExpect(status().isUnauthorized());
        }
        
        // --- Unauthenticated ---
        
        @Test
        @DisplayName("No cookie returns 401")
        void noCookie_unauthorized() throws Exception {
            mockMvc.perform(delete("/api/auth/sessions/" + UUID.randomUUID()))
                    .andExpect(status().isUnauthorized());
        }
        
        @Test
        @DisplayName("No cookie with a malformed ID still returns 401, not 400")
        void noCookie_malformedId_unauthorized() throws Exception {
            mockMvc.perform(delete("/api/auth/sessions/not-a-uuid"))
                    .andExpect(status().isUnauthorized());
        }
        
        // --- Validation / edge cases ---

        @Test
        @DisplayName("Nonexistent session ID returns 404 and deletes nothing")
        void nonexistentId_notFound() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");
            long before = sessionRepository.count();   // after setup, before the request

            mockMvc.perform(delete("/api/auth/sessions/" + UUID.randomUUID()).cookie(cookie))
                    .andExpect(status().isNotFound());

            assertEquals(before, sessionRepository.count());
        }

        @Test
        @DisplayName("Malformed session ID returns 400 and deletes nothing")
        void malformedId_badRequest() throws Exception {
            Cookie cookie = registerAndGetCookie("alice@example.com", "Password123!");
            long before = sessionRepository.count();   // after setup, before the request

            mockMvc.perform(delete("/api/auth/sessions/not-a-uuid").cookie(cookie))
                    .andExpect(status().isBadRequest());

            assertEquals(before, sessionRepository.count());
        }

        // --- Security ---

        @Test
        @DisplayName("Another user's session looks identical to a nonexistent one and stays intact")
        void idorProtection_notFound() throws Exception {
            Cookie alice = registerAndGetCookie("alice@example.com", "Password123!");
            Cookie bob = registerAndGetCookie("bob@example.com", "Password123!");
            long before = sessionRepository.count();

            MvcResult otherUsers = mockMvc.perform(
                    delete("/api/auth/sessions/" + sessionIdFor(bob)).cookie(alice))
                    .andExpect(status().isNotFound())
                    .andReturn();

            MvcResult nonexistent = mockMvc.perform(
                    delete("/api/auth/sessions/" + UUID.randomUUID()).cookie(alice))
                    .andExpect(status().isNotFound())
                    .andReturn();

            assertEquals(otherUsers.getResponse().getContentAsString(),
                         nonexistent.getResponse().getContentAsString());
            assertEquals(before, sessionRepository.count());
            assertTrue(sessionRepository.findBySessionToken(bob.getValue()).isPresent());
        }
    }

}
