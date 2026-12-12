package com.backend.auth.web.user;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.backend.auth.BaseIntegrationTest;
import com.jayway.jsonpath.JsonPath;

import jakarta.servlet.http.Cookie;

/**
 * Read-only user endpoints that return UserProfileDTO(userId, email, role):
 *  - GET /api/me/profile  (any authenticated user, returns their own profile)
 *  - GET /api/users       (ADMIN only, returns every user)
 *
 * Assumes BaseIntegrationTest provides: mockMvc, userRepository, registerAndGetCookie, adminCookie.
 * adminCookie() registers "admin@example.com", so the admin counts as a user in the list.
 */
@DisplayName("User info endpoints")
class UserInfoTest extends BaseIntegrationTest {

    private static final Set<String> PROFILE_FIELDS = Set.of("userId", "email", "role");

    // =====================================================================
    // GET /api/me/profile
    // =====================================================================
    @Nested
    @DisplayName("GET /api/me/profile")
    class Profile {

        // --- Happy path ---

        @Test
        @DisplayName("Returns the caller's own userId, email and USER role")
        void returnsOwnUserIdEmailAndRole() throws Exception {
            Cookie alice = registerAndGetCookie("alice@example.com", "Password123!");

            String body = mockMvc.perform(get("/api/me/profile").cookie(alice))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.email").value("alice@example.com"))
                    .andExpect(jsonPath("$.role").value("USER"))
                    .andReturn().getResponse().getContentAsString();

            // userId must be a real user id, not just any non-empty string
            UUID userId = UUID.fromString(JsonPath.read(body, "$.userId"));
            assertTrue(userRepository.findById(userId).isPresent());
        }

        @Test
        @DisplayName("Admin's profile shows the ADMIN role")
        void adminProfile_showsAdminRole() throws Exception {
            Cookie admin = adminCookie();

            mockMvc.perform(get("/api/me/profile").cookie(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.email").value("admin@example.com"))
                    .andExpect(jsonPath("$.role").value("ADMIN"));
        }

        @Test
        @DisplayName("Different users each get their own profile")
        void differentUsers_getOwnProfile() throws Exception {
            Cookie alice = registerAndGetCookie("alice@example.com", "Password123!");
            Cookie bob = registerAndGetCookie("bob@example.com", "Password123!");

            mockMvc.perform(get("/api/me/profile").cookie(alice))
                    .andExpect(jsonPath("$.email").value("alice@example.com"));
            mockMvc.perform(get("/api/me/profile").cookie(bob))
                    .andExpect(jsonPath("$.email").value("bob@example.com"));
        }

        // --- Unauthenticated ---

        @Test
        @DisplayName("No cookie returns 401")
        void noCookie_unauthorized() throws Exception {
            mockMvc.perform(get("/api/me/profile"))
                    .andExpect(status().isUnauthorized());
        }

        // --- Security ---

        @Test
        @DisplayName("Exposes exactly userId, email and role, nothing else")
        void exposesOnlyExpectedFields() throws Exception {
            Cookie alice = registerAndGetCookie("alice@example.com", "Password123!");

            String body = mockMvc.perform(get("/api/me/profile").cookie(alice))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            Map<String, Object> profile = JsonPath.read(body, "$");
            assertEquals(PROFILE_FIELDS, profile.keySet());
        }
    }

    // =====================================================================
    // GET /api/users  (ADMIN only)
    // =====================================================================
    @Nested
    @DisplayName("GET /api/users (admin listing)")
    class ListUsers {

        // --- Happy path ---

        @Test
        @DisplayName("Admin gets 200 and every registered user with the right role")
        void admin_listsAllUsers() throws Exception {
            Cookie admin = adminCookie();
            registerAndGetCookie("alice@example.com", "Password123!");
            registerAndGetCookie("bob@example.com", "Password123!");

            mockMvc.perform(get("/api/users").cookie(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(3)))
                    .andExpect(jsonPath("$[*].email", containsInAnyOrder(
                            "admin@example.com",
                            "alice@example.com",
                            "bob@example.com")))
                    .andExpect(jsonPath("$[?(@.email == 'admin@example.com')].role").value("ADMIN"))
                    .andExpect(jsonPath("$[?(@.email == 'alice@example.com')].role").value("USER"))
                    .andExpect(jsonPath("$[?(@.email == 'bob@example.com')].role").value("USER"));
        }

        // --- Unauthenticated / Authorization ---

        @Test
        @DisplayName("No cookie returns 401 (GET is not public just because POST /api/users is)")
        void noCookie_unauthorized() throws Exception {
            mockMvc.perform(get("/api/users"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        @DisplayName("Regular user gets 403")
        void regularUser_forbidden() throws Exception {
            Cookie alice = registerAndGetCookie("alice@example.com", "Password123!");

            mockMvc.perform(get("/api/users").cookie(alice))
                    .andExpect(status().isForbidden());
        }

        // --- Security ---

        @Test
        @DisplayName("Every listed user exposes exactly userId, email and role, nothing else")
        void exposesOnlyExpectedFields() throws Exception {
            Cookie admin = adminCookie();
            registerAndGetCookie("alice@example.com", "Password123!");

            String body = mockMvc.perform(get("/api/users").cookie(admin))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            List<Map<String, Object>> users = JsonPath.read(body, "$");
            assertFalse(users.isEmpty());
            for (Map<String, Object> user : users) {
                assertEquals(PROFILE_FIELDS, user.keySet());
            }
        }
    }
}