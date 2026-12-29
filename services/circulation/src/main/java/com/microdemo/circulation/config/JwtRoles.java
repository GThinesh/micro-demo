package com.microdemo.circulation.config;

import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * Reads Keycloak realm roles and the username claim used to link a JWT to a
 * member's loans.
 */
public final class JwtRoles {

    private JwtRoles() {
    }

    public static boolean hasAny(Jwt jwt, String... roles) {
        if (jwt == null) {
            return false;
        }
        Map<String, Object> realmAccess = jwt.getClaimAsMap("realm_access");
        if (realmAccess == null) {
            return false;
        }
        if (!(realmAccess.get("roles") instanceof Collection<?> roleNames)) {
            return false;
        }
        Set<String> wanted = Set.of(roles);
        return roleNames.stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .anyMatch(wanted::contains);
    }

    public static String username(Jwt jwt) {
        if (jwt == null) {
            return null;
        }
        String preferred = jwt.getClaimAsString("preferred_username");
        if (preferred != null && !preferred.isBlank()) {
            return preferred;
        }
        return jwt.getSubject();
    }
}
