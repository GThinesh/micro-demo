package com.microdemo.search.index;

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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class MeilisearchClient {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final int TASK_POLL_ATTEMPTS = 300;
    private static final long TASK_POLL_MILLIS = 50;

    private final String baseUrl;
    private final String apiKey;
    private final String indexName;
    private final ObjectMapper json;
    private final HttpClient http;
    private volatile boolean indexReady;

    public MeilisearchClient(@Value("${search.meilisearch.url}") String baseUrl,
                             @Value("${search.meilisearch.api-key:}") String apiKey,
                             @Value("${search.meilisearch.index:books}") String indexName,
                             ObjectMapper json) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.apiKey = apiKey;
        this.indexName = indexName;
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    }

    public void ensureIndex() {
        if (!indexReady) {
            ensureIndexInternal();
        }
    }

    private synchronized void ensureIndexInternal() {
        if (indexReady) {
            return;
        }
        HttpResponse<String> existing = send("GET", "/indexes/" + encode(indexName), null);
        if (existing.statusCode() == 404) {
            HttpResponse<String> create = send("POST", "/indexes",
                    Map.of("uid", indexName, "primaryKey", "id"));
            requireSuccess("create index", create);
            try {
                waitTask(taskUid(create));
            } catch (IndexBackendException error) {
                // Another writer may have created the index concurrently.
                if (!error.getMessage().contains("index_already_exists")) {
                    throw error;
                }
            }
        } else {
            requireSuccess("get index", existing);
        }
        HttpResponse<String> settings = send("PATCH", "/indexes/" + encode(indexName) + "/settings",
                Map.of("searchableAttributes", List.of("title", "author", "subject")));
        requireSuccess("update index settings", settings);
        waitTask(taskUid(settings));
        indexReady = true;
    }

    public synchronized void recreateIndex() {
        HttpResponse<String> delete = send("DELETE", "/indexes/" + encode(indexName), null);
        if (delete.statusCode() != 404) {
            requireSuccess("delete index", delete);
            try {
                waitTask(taskUid(delete));
            } catch (IndexBackendException error) {
                // Meilisearch accepts the delete asynchronously and then reports
                // index_not_found when the index did not exist yet.
                if (!error.getMessage().contains("index_not_found")) {
                    throw error;
                }
            }
        }
        indexReady = false;
        ensureIndexInternal();
    }

    public void upsertDocuments(List<SearchDocument> documents) {
        if (documents.isEmpty()) {
            return;
        }
        ensureIndex();
        HttpResponse<String> response = send("POST",
                "/indexes/" + encode(indexName) + "/documents?primaryKey=id", documents);
        if (response.statusCode() == 404 && response.body().contains("index_not_found")) {
            indexReady = false;
            ensureIndex();
            response = send("POST",
                    "/indexes/" + encode(indexName) + "/documents?primaryKey=id", documents);
        }
        requireSuccess("upsert documents", response);
        waitTask(taskUid(response));
    }

    public SearchResult search(String query, int limit) {
        ensureIndex();
        HttpResponse<String> response = sendSearch(query, limit);
        if (response.statusCode() == 404 && response.body().contains("index_not_found")) {
            indexReady = false;
            ensureIndex();
            response = sendSearch(query, limit);
        }
        requireSuccess("search", response);
        JsonNode body = json.readTree(response.body());
        List<SearchDocument> documents = new ArrayList<>();
        for (JsonNode hit : body.path("hits")) {
            documents.add(new SearchDocument(
                    UUID.fromString(hit.path("id").asText()),
                    hit.path("title").asText(""),
                    hit.path("author").asText(""),
                    hit.path("isbn").asText(""),
                    hit.path("subject").asText(""),
                    hit.path("description").isString() ? hit.path("description").asText() : null,
                    hit.path("totalCopies").asInt(0),
                    hit.path("availableCopies").asInt(0)));
        }
        long estimatedTotal = body.has("estimatedTotalHits")
                ? body.path("estimatedTotalHits").asLong(documents.size())
                : documents.size();
        return new SearchResult(documents, estimatedTotal);
    }

    public long documentCount() {
        HttpResponse<String> response = send("GET", "/indexes/" + encode(indexName) + "/stats", null);
        if (response.statusCode() == 404) {
            return 0;
        }
        requireSuccess("index stats", response);
        return json.readTree(response.body()).path("numberOfDocuments").asLong(0);
    }

    private HttpResponse<String> sendSearch(String query, int limit) {
        return send("POST", "/indexes/" + encode(indexName) + "/search",
                Map.of("q", query, "limit", limit));
    }

    private HttpResponse<String> send(String method, String path, Object body) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(TIMEOUT)
                    .header("Accept", "application/json");
            if (apiKey != null && !apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey);
            }
            if (body != null) {
                builder.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            } else {
                builder.method(method, HttpRequest.BodyPublishers.noBody());
            }
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException error) {
            throw new IndexBackendException("Meilisearch call failed: " + method + " " + path, error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IndexBackendException("Meilisearch call interrupted: " + method + " " + path, error);
        }
    }

    private void requireSuccess(String action, HttpResponse<String> response) {
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IndexBackendException("Meilisearch " + action + " failed (HTTP "
                    + response.statusCode() + "): " + response.body());
        }
    }

    private long taskUid(HttpResponse<String> response) {
        JsonNode body = json.readTree(response.body());
        if (!body.has("taskUid")) {
            throw new IndexBackendException("Meilisearch response did not contain a taskUid: " + response.body());
        }
        return body.path("taskUid").asLong();
    }

    private void waitTask(long taskUid) {
        for (int attempt = 0; attempt < TASK_POLL_ATTEMPTS; attempt++) {
            HttpResponse<String> response = send("GET", "/tasks/" + taskUid, null);
            requireSuccess("task " + taskUid, response);
            JsonNode task = json.readTree(response.body());
            String status = task.path("status").asText();
            if ("succeeded".equals(status)) {
                return;
            }
            if ("failed".equals(status) || "canceled".equals(status)) {
                JsonNode error = task.path("error");
                throw new IndexBackendException("Meilisearch task " + taskUid + " " + status
                        + " (" + error.path("code").asText("") + "): "
                        + error.path("message").asText(""));
            }
            try {
                Thread.sleep(TASK_POLL_MILLIS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IndexBackendException("Interrupted waiting for Meilisearch task " + taskUid, error);
            }
        }
        throw new IndexBackendException("Timed out waiting for Meilisearch task " + taskUid);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    public record SearchResult(List<SearchDocument> documents, long estimatedTotalHits) {
    }
}
