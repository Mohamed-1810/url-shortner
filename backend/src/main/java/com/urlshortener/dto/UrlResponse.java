package com.urlshortener.dto;

import com.urlshortener.model.Url;

import java.time.Instant;

/** What the API returns for one link. No owner id or internal id: the code is the public handle. */
public record UrlResponse(
        String shortCode,
        String shortUrl,
        String longUrl,
        Instant createdAt,
        Instant expiresAt,
        long clickCount) {

    public static UrlResponse from(Url url, String baseUrl) {
        return new UrlResponse(url.getShortCode(), baseUrl + "/" + url.getShortCode(), url.getLongUrl(),
                url.getCreatedAt(), url.getExpiresAt(), url.getClickCount());
    }
}
