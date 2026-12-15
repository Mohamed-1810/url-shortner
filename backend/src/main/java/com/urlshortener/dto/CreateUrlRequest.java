package com.urlshortener.dto;

import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;

/** JSON body of POST /api/urls. */
public record CreateUrlRequest(
        // Only http(s) with a host. Blocks "javascript:alert(1)", "data:...", "file:///..." etc.,
        // which would run code or open local files in the browser of whoever clicks the short link.
        @NotBlank
        @Size(max = 2048, message = "must be at most 2048 characters")
        @Pattern(regexp = "(?i)^https?://[^\\s/?#]+[^\\s]*$", message = "must be an http:// or https:// URL")
        String longUrl,

        /* Optional. ISO-8601, e.g. "2027-01-31T18:30:00Z". Must be in the future. */
        @Future
        Instant expiresAt) {
}
