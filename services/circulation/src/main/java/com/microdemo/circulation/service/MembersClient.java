package com.microdemo.circulation.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

/**
 * Reads the caller's member profile from Members' REST API over the mesh,
 * forwarding the caller's own bearer token so Members resolves the identity
 * and returns its decrypted status without Circulation ever seeing PII.
 */
@Component
public class MembersClient {

    private final String baseUrl;
    private final Duration timeout;
    private final HttpClient http;
    private final ObjectMapper json;

    public MembersClient(@Value("${circulation.members.base-url}") String baseUrl,
                         @Value("${circulation.members.timeout-ms:3000}") long timeoutMs,
                         ObjectMapper json) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    public MemberProfile fetchMe(String bearerToken) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/me"))
                .timeout(timeout)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + bearerToken)
                .GET()
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException error) {
            throw new MembersUnavailableException("Members service is unavailable", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new MembersUnavailableException("Members lookup was interrupted", error);
        }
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

    public record MemberProfile(UUID id, String username, String status) {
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
}
