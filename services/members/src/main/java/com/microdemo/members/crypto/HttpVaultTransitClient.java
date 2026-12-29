package com.microdemo.members.crypto;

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
import java.util.Map;

@Component
public class HttpVaultTransitClient implements VaultTransitClient {

    private static final int MAX_ERROR_BODY = 200;

    private final String baseUrl;
    private final String keyName;
    private final String token;
    private final Duration timeout;
    private final HttpClient http;
    private final ObjectMapper json;

    public HttpVaultTransitClient(
            @Value("${members.vault.url}") String baseUrl,
            @Value("${members.vault.token:}") String token,
            @Value("${members.vault.key-name}") String keyName,
            @Value("${members.vault.timeout-ms:2000}") long timeoutMs,
            ObjectMapper json) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.keyName = keyName;
        this.token = token;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(this.timeout).build();
    }

    @Override
    public String encrypt(String plaintextBase64) {
        JsonNode body = call("/v1/transit/encrypt/" + keyName, Map.of("plaintext", plaintextBase64), "encrypt");
        return requiredText(body, "ciphertext", "encrypt");
    }

    @Override
    public String decrypt(String ciphertext) {
        JsonNode body = call("/v1/transit/decrypt/" + keyName, Map.of("ciphertext", ciphertext), "decrypt");
        return requiredText(body, "plaintext", "decrypt");
    }

    private JsonNode call(String path, Map<String, String> payload, String operation) {
        if (token == null || token.isBlank()) {
            throw new PiiCryptoException("Vault Transit token is not configured");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("X-Vault-Token", token)
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new PiiCryptoException("Vault Transit " + operation + " failed with HTTP "
                        + response.statusCode() + ": " + truncate(response.body()));
            }
            return json.readTree(response.body()).path("data");
        } catch (IOException error) {
            throw new PiiCryptoException("Vault Transit " + operation + " request failed", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new PiiCryptoException("Vault Transit " + operation + " request interrupted", error);
        }
    }

    private static String requiredText(JsonNode body, String field, String operation) {
        JsonNode value = body.path(field);
        if (value.isMissingNode() || !value.isString() || value.asText().isBlank()) {
            throw new PiiCryptoException("Vault Transit " + operation + " response is missing " + field);
        }
        return value.asText();
    }

    private static String truncate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() <= MAX_ERROR_BODY ? body : body.substring(0, MAX_ERROR_BODY);
    }
}
