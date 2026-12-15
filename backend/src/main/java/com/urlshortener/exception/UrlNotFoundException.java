package com.urlshortener.exception;

/**
 * No link with this code, or (for delete) not one of yours. Mapped to 404.
 * Using the same 404 for "not yours" avoids revealing which codes exist.
 */
public class UrlNotFoundException extends RuntimeException {
    public UrlNotFoundException() {
        super("Short link not found");
    }
}
