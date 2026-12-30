package com.microdemo.bff;

import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** Validates optional/required bearer tokens at the BFF edge. */
@Component
public class BffAuth {

    private static final String BEARER = "Bearer ";

    private final JwtDecoder decoder;

    public BffAuth(JwtDecoder decoder) {
        this.decoder = decoder;
    }

    public Optional<Authenticated> optional(String authorizationHeader) {
        if (authorizationHeader == null || authorizationHeader.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(required(authorizationHeader));
    }

    public Authenticated required(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.regionMatches(true, 0, BEARER, 0, 7)
                || authorizationHeader.substring(7).isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "A bearer token is required");
        }
        String token = authorizationHeader.substring(7).trim();
        Jwt jwt;
        try {
            jwt = decoder.decode(token);
        } catch (JwtException error) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid or expired bearer token");
        }
        String username = jwt.getClaimAsString("preferred_username");
        if (username == null || username.isBlank()) {
            username = jwt.getSubject();
        }
        return new Authenticated(jwt.getSubject(), username, authorizationHeader);
    }

    public Optional<Authenticated> optionalWithoutFailure(String authorizationHeader) {
        if (authorizationHeader == null || authorizationHeader.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(required(authorizationHeader));
    }

    public record Authenticated(String subject, String username, String authorizationHeader) {
    }
}
