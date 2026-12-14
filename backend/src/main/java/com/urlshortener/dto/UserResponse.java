package com.urlshortener.dto;

import com.urlshortener.model.User;

import java.time.Instant;

/** What we show about a user. Deliberately has NO passwordHash, so it can never leak. */
public record UserResponse(Long id, String email, String role, Instant createdAt) {

    public static UserResponse from(User user) {
        return new UserResponse(user.getId(), user.getEmail(), user.getRole().name(), user.getCreatedAt());
    }
}
