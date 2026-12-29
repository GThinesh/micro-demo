package com.microdemo.search.rebuild;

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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Reads Catalog's public in-cluster REST API for rebuilds. Search runs in the
 * same mesh namespace as Catalog, so calls travel over ambient mTLS.
 */
@Component
public class CatalogClient {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final String baseUrl;
    private final ObjectMapper json;
    private final HttpClient http;

    public CatalogClient(@Value("${search.catalog.base-url}") String baseUrl, ObjectMapper json) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    }

    public List<UUID> listBookIds() {
        JsonNode books = getJson("/books");
        if (!books.isArray()) {
            throw new CatalogClientException("Catalog /books response is not an array");
        }
        List<UUID> ids = new ArrayList<>();
        for (JsonNode book : books) {
            ids.add(UUID.fromString(book.path("id").asText()));
        }
        return ids;
    }

    public CatalogBook fetchBook(UUID id) {
        JsonNode book = getJson("/books/" + id);
        List<CatalogBook.CatalogCopy> copies = new ArrayList<>();
        for (JsonNode copy : book.path("copies")) {
            copies.add(new CatalogBook.CatalogCopy(
                    UUID.fromString(copy.path("id").asText()),
                    copy.hasNonNull("barcode") ? copy.get("barcode").asText() : null,
                    copy.path("available").asBoolean(false)));
        }
        return new CatalogBook(
                UUID.fromString(book.path("id").asText()),
                book.path("title").asText(),
                book.path("author").asText(),
                book.path("isbn").asText(),
                book.path("subject").asText(),
                book.hasNonNull("description") ? book.get("description").asText() : null,
                book.path("totalCopies").asInt(0),
                book.path("availableCopies").asInt(0),
                copies);
    }

    private JsonNode getJson(String path) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(TIMEOUT)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new CatalogClientException("Catalog GET " + path + " failed with HTTP "
                        + response.statusCode());
            }
            return json.readTree(response.body());
        } catch (IOException error) {
            throw new CatalogClientException("Catalog GET " + path + " failed", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new CatalogClientException("Catalog GET " + path + " was interrupted", error);
        }
    }

    public static class CatalogClientException extends RuntimeException {
        public CatalogClientException(String message) {
            super(message);
        }

        public CatalogClientException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
