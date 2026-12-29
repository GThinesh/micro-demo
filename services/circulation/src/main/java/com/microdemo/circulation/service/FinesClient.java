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

/**
 * Reads the caller's outstanding fine balance from Fines over the mesh,
 * forwarding the caller's own bearer token so Fines resolves the identity.
 * Any failure is surfaced so the borrow saga can fail closed and compensate.
 */
@Component
public class FinesClient {

    private final String baseUrl;
    private final Duration timeout;
    private final HttpClient http;
    private final ObjectMapper json;

    public FinesClient(@Value("${circulation.fines.base-url}") String baseUrl,
                       @Value("${circulation.fines.timeout-ms:3000}") long timeoutMs,
                       ObjectMapper json) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    public FineSummary fetchSummary(String bearerToken) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/me/summary"))
                .timeout(timeout)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + bearerToken)
                .GET()
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException error) {
            throw new FinesUnavailableException("Fines service is unavailable", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new FinesUnavailableException("Fines lookup was interrupted", error);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new FinesUnavailableException("Fines service returned HTTP " + response.statusCode());
        }
        try {
            JsonNode body = json.readTree(response.body());
            if (!body.hasNonNull("totalOutstanding")) {
                throw new FinesUnavailableException("Fines service returned an incomplete summary");
            }
            long totalOutstanding = body.get("totalOutstanding").asLong(-1);
            if (totalOutstanding < 0) {
                throw new FinesUnavailableException("Fines service returned a negative balance");
            }
            String currency = body.hasNonNull("currency") ? body.get("currency").asText() : "INR";
            return new FineSummary(totalOutstanding, currency);
        } catch (FinesUnavailableException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new FinesUnavailableException("Fines service returned an unreadable summary", error);
        }
    }

    public record FineSummary(long totalOutstanding, String currency) {
    }

    public static class FinesUnavailableException extends RuntimeException {
        public FinesUnavailableException(String message) {
            super(message);
        }

        public FinesUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
