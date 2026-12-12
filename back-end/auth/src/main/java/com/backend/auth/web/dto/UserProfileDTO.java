package com.backend.auth.web.dto;

import java.util.UUID;

import com.backend.auth.model.User;
import com.backend.auth.model.UserRole;

public record UserProfileDTO(UUID userId, String email, UserRole role) {
	
	public static UserProfileDTO from(User u) {
		return new UserProfileDTO(u.getUserId(), u.getEmail(), u.getRole());
	}

}
