package com.urlshortener.exception;

/** The link exists but its expires_at has passed. Mapped to 410 Gone ("it was here, it's gone for good"). */
public class UrlExpiredException extends RuntimeException {
    public UrlExpiredException() {
        super("Short link has expired");
    }
}
