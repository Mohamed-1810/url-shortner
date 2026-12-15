package com.urlshortener.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * One row of the "urls" table (V1 + V3 migrations).
 *
 * Used for READING links (redirect, list). New rows are written by
 * UrlRepository.insertIfAbsent (INSERT ... ON CONFLICT DO NOTHING), not by JPA's save(),
 * because JPA has no way to say "insert unless this code is taken".
 */
@Entity
@Table(name = "urls")
@Getter
@Setter
@NoArgsConstructor // JPA needs a no-arg constructor
public class Url {

    /** Internal row number from urls_id_seq. Never shown to users; the short code is the public handle. */
    @Id
    private Long id;

    /** 7 random characters (older links from before the switch have 1-4 character codes). */
    @Column(name = "short_code", nullable = false, updatable = false, length = 16)
    private String shortCode;

    @Column(name = "long_url", nullable = false, updatable = false, columnDefinition = "text")
    private String longUrl;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** null = never expires. */
    @Column(name = "expires_at")
    private Instant expiresAt;

    /**
     * Only ever changed by UrlRepository.incrementClickCount (one atomic SQL UPDATE),
     * never by setting this field and saving: that would lose clicks under concurrency.
     */
    @Column(name = "click_count", nullable = false)
    @Setter(lombok.AccessLevel.NONE)
    private long clickCount = 0;

    /** The user who created the link. A plain id, not a @ManyToOne: we never need the User here. */
    @Column(name = "owner_id")
    private Long ownerId;

    public boolean isExpired(Instant now) {
        return expiresAt != null && !expiresAt.isAfter(now);
    }
}
