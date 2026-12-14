package com.urlshortener.exception;

/** Wrong email OR wrong password. Same message for both, so attackers can't tell which. 401. */
public class InvalidCredentialsException extends RuntimeException {
    public InvalidCredentialsException() {
        super("Invalid email or password");
    }
}
