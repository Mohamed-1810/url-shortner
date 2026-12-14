package com.urlshortener.exception;

/** Thrown by register when the email is taken. Mapped to 409 by GlobalExceptionHandler. */
public class EmailAlreadyExistsException extends RuntimeException {
    public EmailAlreadyExistsException() {
        super("An account with this email already exists");
    }
}
