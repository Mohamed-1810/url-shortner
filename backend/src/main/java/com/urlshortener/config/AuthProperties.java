package com.urlshortener.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Typed view of the "app.auth.*" block in application.yml.
 * Spring binds env vars (JWT_SECRET, ...) -> yml placeholders -> this record.
 */
@ConfigurationProperties(prefix = "app.auth")
public record AuthProperties(
        String jwtSecret,
        Duration accessTtl,
        String issuer,
        String adminEmail,
        String adminPassword) {
}
