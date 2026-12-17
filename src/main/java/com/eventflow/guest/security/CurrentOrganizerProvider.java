package com.eventflow.guest.security;

import java.util.UUID;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * Extracts validated organizer UUID and bearer token value from the current JWT authentication.
 */
@Component
public class CurrentOrganizerProvider {

    public UUID requireOrganizerId(Authentication authentication) {
        Jwt jwt = requireJwt(authentication);
        String subject = jwt.getSubject();
        if (subject == null || subject.isBlank()) {
            throw new BadCredentialsException("JWT subject claim is missing");
        }
        try {
            return UUID.fromString(subject);
        } catch (IllegalArgumentException ex) {
            throw new BadCredentialsException("JWT subject claim is not a valid UUID", ex);
        }
    }

    public String requireBearerToken(Authentication authentication) {
        return requireJwt(authentication).getTokenValue();
    }

    private Jwt requireJwt(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new BadCredentialsException("Missing authenticated principal");
        }
        if (authentication instanceof JwtAuthenticationToken jwtAuth) {
            return jwtAuth.getToken();
        }
        if (authentication.getPrincipal() instanceof Jwt jwt) {
            return jwt;
        }
        throw new BadCredentialsException("Authenticated principal does not carry a JWT");
    }
}
