package com.backend.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.backend.auth.model.User;
import com.backend.auth.model.UserRole;
import com.backend.auth.repo.SessionRepository;
import com.backend.auth.repo.UserRepository;
import com.jayway.jsonpath.JsonPath;

import jakarta.servlet.http.Cookie;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class BaseIntegrationTest {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected JdbcTemplate jdbcTemplate;
    
    @Autowired
    protected SessionRepository sessionRepository;
    
    @Autowired
    protected UserRepository userRepository;
    
    @Autowired
    protected RecordingEmailSender outbox;

    @BeforeEach
    void resetDatabase() {
        jdbcTemplate.execute("""
            DO $$
            DECLARE
                tables TEXT;
            BEGIN
                SELECT string_agg(format('%I.%I', schemaname, tablename), ', ')
                INTO tables
                FROM pg_tables
                WHERE schemaname = 'public'
                  AND tablename NOT IN ('flyway_schema_history', 'databasechangelog', 'databasechangeloglock');

                IF tables IS NOT NULL THEN
                    EXECUTE 'TRUNCATE TABLE ' || tables || ' RESTART IDENTITY CASCADE';
                END IF;
            END $$;
        """);
    }
    
    @BeforeEach
    void resetOutbox() {
        outbox.reset();
    }

    // --- Reusable Auth Helpers ---

    protected Cookie registerAndGetCookie(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/users")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "%s", "password": "%s"}
                """.formatted(email, password)))
                .andExpect(status().isCreated())
                .andExpect(cookie().exists("SessionToken"))
                .andReturn();

        return result.getResponse().getCookie("SessionToken");
    }

    protected Cookie loginAndGetCookie(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"email": "%s", "password": "%s"}
                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andExpect(cookie().exists("SessionToken"))
                .andReturn();

        return result.getResponse().getCookie("SessionToken");
    }
    
    protected UUID sessionIdFor(Cookie sessionCookie) {
        return sessionRepository.findBySessionToken(sessionCookie.getValue())
                .orElseThrow(() -> new AssertionError("No session found for cookie value"))
                .getSessionId();
    }

    protected Cookie adminCookie() throws Exception {
        String email = "admin@example.com";
        String password = "Password123!";

        Cookie cookie = registerAndGetCookie(email, password);

        // Get the new user's ID from the profile endpoint
        String body = mockMvc.perform(get("/api/me/profile").cookie(cookie))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        UUID userId = UUID.fromString(JsonPath.read(body, "$.userId"));

        User admin = userRepository.findById(userId).orElseThrow();
        admin.setRole(UserRole.ADMIN);          
        userRepository.save(admin);

        // Fresh login so the new session reflects the ADMIN role
        return loginAndGetCookie(email, password);
    }
}