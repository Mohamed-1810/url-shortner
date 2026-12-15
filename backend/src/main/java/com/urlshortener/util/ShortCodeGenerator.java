package com.urlshortener.util;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;

/**
 * Makes a random 7-character code from 0-9, a-z, A-Z: 62^7 = about 3.5 trillion possible codes.
 *
 * This class does NOT guarantee uniqueness: the UNIQUE index on urls.short_code does.
 * UrlService inserts with ON CONFLICT DO NOTHING and asks for a new code if it was taken.
 *
 * SecureRandom, not Random / Math.random(): those are simple formulas, so anyone who sees a
 * few codes could predict the next ones. SecureRandom is built to be unpredictable.
 * One shared instance is thread-safe; under extreme load threads would queue on it.
 *
 * A Spring bean (not a static helper) so tests can swap it and force a collision.
 */
@Component
public class ShortCodeGenerator {

    public static final int LENGTH = 7;
    public static final String ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";

    private final SecureRandom random = new SecureRandom();

    public String next() {
        char[] code = new char[LENGTH];
        for (int i = 0; i < LENGTH; i++) {
            code[i] = ALPHABET.charAt(random.nextInt(ALPHABET.length())); // 0..61, each equally likely
        }
        return new String(code);
    }
}
