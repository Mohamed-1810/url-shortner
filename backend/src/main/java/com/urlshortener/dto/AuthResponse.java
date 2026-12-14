package com.urlshortener.dto;

/** Login response. Keep this shape stable: adding refresh tokens later must not break the frontend. */
public record AuthResponse(String accessToken, String tokenType, long expiresIn, UserResponse user) {
}
