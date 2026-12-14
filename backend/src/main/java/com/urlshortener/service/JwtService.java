package com.urlshortener.service;

import com.urlshortener.config.AuthProperties;
import com.urlshortener.model.User;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * Creates (signs) access tokens. Verifying incoming tokens is NOT done here: the
 * oauth2-resource-server filter does that with the JwtDecoder bean from JwtConfig.
 */
@Service
public class JwtService {

    private final JwtEncoder encoder;
    private final AuthProperties props;

    public JwtService(JwtEncoder encoder, AuthProperties props) {
        this.encoder = encoder;
        this.props = props;
    }

    public String issue(User user) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(props.issuer())                           // iss
                .issuedAt(now)                                    // iat
                .expiresAt(now.plus(props.accessTtl()))           // exp
                .subject(String.valueOf(user.getId()))            // sub = user id (not the email)
                .claim("role", user.getRole().name())             // used for hasRole()
                .claim("ver", user.getTokenVersion())             // used to revoke all tokens
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    public long ttlSeconds() {
        return props.accessTtl().toSeconds();
    }
}
