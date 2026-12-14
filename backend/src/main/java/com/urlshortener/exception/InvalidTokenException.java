package com.urlshortener.exception;

/**
 * The JWT is cryptographically valid but no longer acceptable: the user was deleted, banned,
 * or their token_version changed. 401, so the frontend logs the user out.
 */
public class InvalidTokenException extends RuntimeException {
    public InvalidTokenException() {
        super("Token is no longer valid");
    }
}
