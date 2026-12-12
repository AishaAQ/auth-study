package com.backend.auth.web;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.backend.auth.model.User;
import com.backend.auth.service.SessionService;
import com.backend.auth.web.dto.SessionDTO;
import com.backend.auth.web.dto.UserDTO;
import com.backend.auth.web.security.ClientInfo;
import com.backend.auth.web.security.SecurityContext;
import com.backend.auth.web.security.SessionCookieFactory;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

@RestController
public class SessionController {
	
	private final SessionService sessionService;
	private final SessionCookieFactory cookieFactory;
	
	public SessionController(SessionService sessionService, SessionCookieFactory cookieFactory) {
		this.sessionService = sessionService;
		this.cookieFactory = cookieFactory;
	}
	
	@PostMapping("/api/auth/sessions")
	public ResponseEntity<?> create(@RequestBody @Valid UserDTO user, HttpServletRequest request, HttpServletResponse response) {
		
		ClientInfo client = ClientInfo.from(request);
		
		String sessionToken = sessionService.createSession(user.email, user.password, client.userAgent(), client.ipAddress());
		
		response.addHeader(HttpHeaders.SET_COOKIE, cookieFactory.create(sessionToken).toString());

	    return ResponseEntity.ok().build();
		
	}
	
	@GetMapping("/api/auth/sessions")
	public List<SessionDTO> getSessions() {
	    UUID currentUserId = SecurityContext.getCurrentUser().getUserId();
	    return sessionService.getSessions(currentUserId).stream()
	            .map(SessionDTO::from)
	            .toList();
	}
	
	@DeleteMapping("/api/auth/sessions/current")
	public ResponseEntity<?> delete(@CookieValue(value = "SessionToken", required = false) String sessionToken, 
			HttpServletResponse response) {
		
	    if (sessionToken != null) {
	        sessionService.deleteSession(sessionToken);
	    }
	    
	    response.addHeader(HttpHeaders.SET_COOKIE, cookieFactory.clear().toString());

	    return ResponseEntity.noContent().build();
		
	}
	
	@DeleteMapping("/api/auth/sessions")
	public ResponseEntity<Void> deleteAllUserSessions(HttpServletResponse response) {
		User currentUser = SecurityContext.getCurrentUser();
		sessionService.deleteSessions(currentUser.getUserId());
		response.addHeader(HttpHeaders.SET_COOKIE, cookieFactory.clear().toString());
		return ResponseEntity.noContent().build();
	}
	
	@DeleteMapping("/api/auth/sessions/{sessionId}")
	public ResponseEntity<Void> deleteSession(
			@PathVariable UUID sessionId,
			@CookieValue(value = "SessionToken", required = false) String currentSessionToken,
			HttpServletResponse response) {
		User currentUser = SecurityContext.getCurrentUser();
		boolean wasCurrentSession = sessionService.sessionExists(sessionId, currentSessionToken);
		boolean deleted = sessionService.deleteSession(sessionId, currentUser.getUserId());
		
		if (!deleted) return ResponseEntity.notFound().build();
		
		if (wasCurrentSession) response.addHeader(HttpHeaders.SET_COOKIE, cookieFactory.clear().toString());
		return ResponseEntity.noContent().build();
	}

}
