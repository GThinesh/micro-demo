package com.microdemo.fines.service;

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
 * REST client of Members over the ambient mesh. User-scoped reads forward the
 * caller's own bearer token; the internal delinquency transition is a
 * mesh-only path (STRICT mTLS, not routed by Kong) with no user token.
 */
@Component
public class MembersClient {

    private final String baseUrl;
    private final Duration timeout;
    private final HttpClient http;
    private final ObjectMapper json;

    public MembersClient(@Value("${fines.members.base-url}") String baseUrl,
                         @Value("${fines.members.timeout-ms:3000}") long timeoutMs,
                         ObjectMapper json) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    /**
     * Resolves a username to member id/status using Members' mesh-only,
     * PII-free internal lookup. Fines never needs PII, so this path avoids
     * Vault Transit decryption and cannot be degraded by Vault latency.
     */
    public MemberProfile fetchIdentity(String username) {
        String encoded = URLEncoder.encode(username, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(baseUrl + "/internal/by-username/" + encoded))
                .timeout(timeout)
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = send(request);
        if (response.statusCode() == 404) {
            throw new MemberProfileNotFoundException("No member profile is linked to this account");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new MembersUnavailableException("Members service returned HTTP " + response.statusCode());
        }
        try {
            JsonNode body = json.readTree(response.body());
            return new MemberProfile(
                    UUID.fromString(body.path("id").asText()),
                    body.path("username").asText(),
                    body.path("status").asText());
        } catch (RuntimeException error) {
            throw new MembersUnavailableException("Members service returned an unreadable profile", error);
        }
    }

    /**
     * Calls Members' mesh-only internal delinquency transition. Idempotent:
     * Members reports {@code changed=false} when the member is already
     * DELINQUENT or cannot transition from its current status.
     */
    public InternalDelinquency markDelinquent(UUID memberId) {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(baseUrl + "/internal/" + memberId + "/delinquent"))
                .timeout(timeout)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> response = send(request);
        if (response.statusCode() == 404) {
            throw new MemberNotFoundException("Member " + memberId + " not found");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new MembersUnavailableException("Members service returned HTTP " + response.statusCode());
        }
        try {
            JsonNode body = json.readTree(response.body());
            return new InternalDelinquency(
                    UUID.fromString(body.path("id").asText()),
                    body.path("status").asText(),
                    body.path("changed").asBoolean(false));
        } catch (RuntimeException error) {
            throw new MembersUnavailableException("Members service returned an unreadable response", error);
        }
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException error) {
            throw new MembersUnavailableException("Members service is unavailable", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new MembersUnavailableException("Members call was interrupted", error);
        }
    }

    public record MemberProfile(UUID id, String username, String status) {
    }

    public record InternalDelinquency(UUID id, String status, boolean changed) {
    }

    public static class MembersUnavailableException extends RuntimeException {
        public MembersUnavailableException(String message) {
            super(message);
        }

        public MembersUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static class MemberProfileNotFoundException extends RuntimeException {
        public MemberProfileNotFoundException(String message) {
            super(message);
        }
    }

    public static class MemberNotFoundException extends RuntimeException {
        public MemberNotFoundException(String message) {
            super(message);
        }
    }
}
