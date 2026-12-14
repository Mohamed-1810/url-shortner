package com.urlshortener.model;

/**
 * Roles a user can have. Stored in the DB as the enum NAME ("USER"/"ADMIN"),
 * and copied into the JWT as the "role" claim.
 */
public enum Role {
    USER,
    ADMIN
}
