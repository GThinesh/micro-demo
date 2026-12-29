package com.microdemo.notifications.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

/**
 * Client of Members' mesh-only internal endpoints. Identity lookups resolve
 * usernames to member ids without PII; the contact lookup decrypts the member's
 * email through Vault Transit for notification delivery. Neither path is routed
 * by Kong; STRICT ambient mTLS restricts callers to mesh-enrolled workloads.
 */
@Component
public class MembersClient {

    private final String baseUrl;
    private final Duration timeout;
    private final HttpClient http;
    private final ObjectMapper json;

    public MembersClient(@Value("${notifications.members.base-url}") String baseUrl,
                         @Value("${notifications.members.timeout-ms:3000}") long timeoutMs,
                         ObjectMapper json) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    public MemberIdentity fetchIdentity(String username) {
        String encoded = URLEncoder.encode(username, StandardCharsets.UTF_8);
        HttpResponse<String> response = send("/internal/by-username/" + encoded);
        if (response.statusCode() == 404) {
            throw new MemberNotFoundException("No member profile is linked to username " + username);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new MembersUnavailableException("Members service returned HTTP " + response.statusCode());
        }
        try {
            JsonNode body = json.readTree(response.body());
            return new MemberIdentity(
                    UUID.fromString(body.path("id").asText()),
                    body.path("username").asText(),
                    body.path("status").asText());
        } catch (RuntimeException error) {
            throw new MembersUnavailableException("Members service returned an unreadable identity", error);
        }
    }

    public MemberContact fetchContact(UUID memberId) {
        HttpResponse<String> response = send("/internal/" + memberId + "/contact");
        if (response.statusCode() == 404) {
            throw new MemberNotFoundException("Member " + memberId + " not found");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new MembersUnavailableException("Members service returned HTTP " + response.statusCode());
        }
        try {
            JsonNode body = json.readTree(response.body());
            return new MemberContact(
                    UUID.fromString(body.path("id").asText()),
                    body.path("username").asText(),
                    body.path("email").asText());
        } catch (RuntimeException error) {
            throw new MembersUnavailableException("Members service returned unreadable contact details", error);
        }
    }

    private HttpResponse<String> send(String path) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(timeout)
                .header("Accept", "application/json")
                .GET()
                .build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException error) {
            throw new MembersUnavailableException("Members service is unavailable", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new MembersUnavailableException("Members call was interrupted", error);
        }
    }

    public record MemberIdentity(UUID id, String username, String status) {
    }

    public record MemberContact(UUID id, String username, String email) {
    }

    public static class MembersUnavailableException extends RuntimeException {
        public MembersUnavailableException(String message) {
            super(message);
        }

        public MembersUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static class MemberNotFoundException extends RuntimeException {
        public MemberNotFoundException(String message) {
            super(message);
        }
    }
}
