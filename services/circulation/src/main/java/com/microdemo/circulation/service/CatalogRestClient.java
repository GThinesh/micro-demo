package com.microdemo.circulation.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Best-effort lookup of book title/author from Catalog's public REST API so
 * loans can show readable titles in "my loans" without storing PII.
 */
@Component
public class CatalogRestClient {

    private static final Logger log = LoggerFactory.getLogger(CatalogRestClient.class);

    private final String baseUrl;
    private final Duration timeout;
    private final HttpClient http;
    private final ObjectMapper json;

    public CatalogRestClient(@Value("${circulation.catalog.rest-base-url}") String baseUrl,
                             @Value("${circulation.catalog.rest-timeout-ms:2000}") long timeoutMs,
                             ObjectMapper json) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    public Optional<BookInfo> fetchBook(UUID bookId) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/books/" + bookId))
                .timeout(timeout)
                .header("Accept", "application/json")
                .GET()
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return Optional.empty();
            }
            JsonNode book = json.readTree(response.body());
            return Optional.of(new BookInfo(
                    book.hasNonNull("title") ? book.get("title").asText() : null,
                    book.hasNonNull("author") ? book.get("author").asText() : null,
                    book.hasNonNull("totalCopies") ? book.get("totalCopies").asInt() : null,
                    book.hasNonNull("availableCopies") ? book.get("availableCopies").asInt() : null));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception error) {
            log.debug("Could not fetch catalog metadata for book {}: {}", bookId, error.toString());
            return Optional.empty();
        }
    }

    public record BookInfo(String title, String author, Integer totalCopies, Integer availableCopies) {
    }
}
