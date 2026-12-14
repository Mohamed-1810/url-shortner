package com.urlshortener.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.nio.charset.StandardCharsets;

/** JSON body of POST /api/auth/login. No strength rules here: just reject empty / absurd input. */
public record LoginRequest(
        @NotBlank @Size(max = 255)
        String email,

        @NotBlank @Size(max = 64)
        String password) {

    @AssertTrue(message = "password is too long (max 72 bytes)")
    public boolean isPasswordWithinBcryptLimit() {
        return password == null || password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }
}
