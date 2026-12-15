package com.urlshortener.dto;

import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Who is calling, as read from the already-verified JWT: "sub" = user id, "ver" = token_version.
 * Controllers build it once with from(jwt); services never see the Jwt type.
 */
public record CurrentUser(long id, Integer tokenVersion) {

    public static CurrentUser from(Jwt jwt) {
        Number ver = jwt.getClaim("ver");
        return new CurrentUser(Long.parseLong(jwt.getSubject()), ver == null ? null : ver.intValue());
    }
}
