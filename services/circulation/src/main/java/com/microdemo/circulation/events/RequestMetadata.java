package com.microdemo.circulation.events;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@Component
public class RequestMetadata {

    private static final String CORRELATION_HEADER = "X-Correlation-ID";
    private static final String TRACEPARENT_HEADER = "traceparent";

    public String actor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return "system";
        }
        if (authentication.getPrincipal() instanceof Jwt jwt) {
            String username = firstNonBlank(jwt.getClaimAsString("preferred_username"), jwt.getSubject());
            if (username != null) {
                return username;
            }
        }
        String name = authentication.getName();
        if (name == null || name.isBlank() || "anonymousUser".equals(name)) {
            return "system";
        }
        return name;
    }

    public String correlationId() {
        HttpServletRequest request = currentRequest();
        if (request != null) {
            String header = request.getHeader(CORRELATION_HEADER);
            if (header != null && !header.isBlank()) {
                return header.trim();
            }
        }
        return UUID.randomUUID().toString();
    }

    public String traceparent() {
        HttpServletRequest request = currentRequest();
        if (request != null) {
            String header = request.getHeader(TRACEPARENT_HEADER);
            if (header != null && !header.isBlank()) {
                return header.trim();
            }
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        return "00-%016x%016x-%016x-01".formatted(
                random.nextLong(), random.nextLong(), random.nextLong());
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        if (second != null && !second.isBlank()) {
            return second;
        }
        return null;
    }

    private static HttpServletRequest currentRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return servletAttributes.getRequest();
        }
        return null;
    }
}
