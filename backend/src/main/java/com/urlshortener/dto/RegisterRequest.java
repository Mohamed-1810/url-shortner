package com.urlshortener.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.nio.charset.StandardCharsets;

/** JSON body of POST /api/auth/register. Validation runs because the controller uses @Valid. */
public record RegisterRequest(
        @NotBlank @Email @Size(max = 255)
        String email,

        // 64 chars max: BCrypt only uses the first 72 BYTES, and non-ASCII characters take several bytes.
        @NotBlank
        @Size(min = 8, max = 64, message = "must be 8 to 64 characters")
        @Pattern(regexp = "^(?=.*[A-Za-z])(?=.*\\d).+$", message = "must contain a letter and a digit")
        String password) {

    @AssertTrue(message = "password is too long (max 72 bytes)")
    public boolean isPasswordWithinBcryptLimit() {
        return password == null || password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }
}
