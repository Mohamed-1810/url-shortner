package com.urlshortener.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * JPA entity: one instance = one row of the "users" table (see V2__create_users.sql).
 * Entities stay inside the service layer; controllers return DTOs instead.
 */
@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor // JPA needs a no-arg constructor
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY) // BIGSERIAL: the DB assigns the id
    private Long id;

    /** Always stored trimmed + lowercased (see AuthService.normalizeEmail). */
    @Column(nullable = false)
    private String email;

    /** BCrypt hash. NEVER the raw password. */
    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Role role = Role.USER;

    /** false = banned. We keep the row so the user's links and history survive. */
    @Column(nullable = false)
    private boolean enabled = true;

    /** Copied into the JWT as "ver". Bumping it invalidates every token this user holds. */
    @Column(name = "token_version", nullable = false)
    private int tokenVersion = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
