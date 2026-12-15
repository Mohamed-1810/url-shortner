package com.urlshortener.exception;

/**
 * Every random code we tried was already taken. With 3.5 trillion possible codes this should
 * practically never happen; if it does, the code space is filling up or the generator is broken.
 * Mapped to 503 so the client knows it may simply try again.
 */
public class ShortCodeUnavailableException extends RuntimeException {
    public ShortCodeUnavailableException(int attempts) {
        super("Could not find a free short code after " + attempts + " attempts, please try again");
    }
}
