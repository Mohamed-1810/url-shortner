package com.urlshortener.exception;

/** Password was correct but the account is banned (enabled = false). 403. */
public class AccountDisabledException extends RuntimeException {
    public AccountDisabledException() {
        super("This account has been disabled");
    }
}
