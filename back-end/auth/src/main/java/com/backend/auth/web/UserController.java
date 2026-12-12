package com.backend.auth.web;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.backend.auth.model.User;
import com.backend.auth.model.UserRole;
import com.backend.auth.service.AccountService;
import com.backend.auth.service.SessionService;
import com.backend.auth.service.UserService;
import com.backend.auth.web.dto.ChangePasswordDTO;
import com.backend.auth.web.dto.UserDTO;
import com.backend.auth.web.dto.UserProfileDTO;
import com.backend.auth.web.security.ClientInfo;
import com.backend.auth.web.security.RequiresRole;
import com.backend.auth.web.security.SecurityContext;
import com.backend.auth.web.security.SessionCookieFactory;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

@RestController
public class UserController {
	
	private final UserService userService;
	private final SessionService sessionService;
	private final AccountService accountService;
	private final SessionCookieFactory cookieFactory;
	
	public UserController(UserService userService, SessionService sessionService, AccountService accountService, SessionCookieFactory cookieFactory) {
		this.userService = userService;
		this.sessionService = sessionService;
		this.accountService = accountService;
		this.cookieFactory = cookieFactory;
	}

	@PostMapping("/api/users")
	public ResponseEntity<?> register(
			@RequestBody @Valid UserDTO user, 
			HttpServletRequest request,
			HttpServletResponse response) {
		
		User newUser = userService.register(user.email, user.password);
		
		ClientInfo client = ClientInfo.from(request);
		
		String sessionToken = sessionService.createSession(newUser, client.userAgent(), client.ipAddress());
		
		response.addHeader(HttpHeaders.SET_COOKIE, cookieFactory.create(sessionToken).toString());

//	    URI location = URI.create("/users/" + newUser.getId()); // optional Location header
	    Map<String, Object> responseBody = Map.of(
	        "email", newUser.getEmail()
	    );

	    return ResponseEntity
	    		.status(HttpStatus.CREATED)
	    		.body(responseBody);
	}
	
	@GetMapping("/api/me/profile")
	public ResponseEntity<UserProfileDTO> getUserProfile() {
		User currentUser = SecurityContext.getCurrentUser();
	    return ResponseEntity.ok(UserProfileDTO.from(currentUser));	
	}
	
	@RequiresRole(UserRole.ADMIN)
	@GetMapping("/api/users")
	public List<UserProfileDTO> getUsers() {
		return userService.getUsers().stream()
				.map(UserProfileDTO::from)
				.toList();
	}
	
	@PutMapping("/api/me/password")
	public ResponseEntity<?> changePassword(
			@RequestBody @Valid ChangePasswordDTO changePasswordDTO, 
			HttpServletRequest request,
			HttpServletResponse response
			) {
		
		String currentPassword = changePasswordDTO.currentPassword;
		String newPassword = changePasswordDTO.newPassword;
		UUID userId = SecurityContext.getCurrentUser().getUserId();
		
		ClientInfo client = ClientInfo.from(request);
		
		String sessionToken = accountService.changePassword(userId, currentPassword, newPassword, client.userAgent(), client.ipAddress());
		
		response.addHeader(HttpHeaders.SET_COOKIE, cookieFactory.create(sessionToken).toString());

	    return ResponseEntity
	    		.status(HttpStatus.OK)
	    		.build();
	}
	
}
