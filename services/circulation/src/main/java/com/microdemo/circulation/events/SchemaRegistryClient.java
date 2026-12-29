package com.microdemo.circulation.events;

import org.apache.avro.Schema;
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
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class SchemaRegistryClient {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final String baseUrl;
    private final ObjectMapper json;
    private final HttpClient http;
    private final Map<String, Integer> registeredIds = new ConcurrentHashMap<>();
    private final Map<Integer, Schema> schemasById = new ConcurrentHashMap<>();

    public SchemaRegistryClient(@Value("${circulation.events.schema-registry-url}") String baseUrl,
                                ObjectMapper json) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    }

    public int register(String subject, String schemaJson) {
        Integer cached = registeredIds.get(subject);
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            cached = registeredIds.get(subject);
            if (cached != null) {
                return cached;
            }
            configureBackward(subject);
            HttpResponse<String> response = send("POST",
                    "/subjects/" + encode(subject) + "/versions?normalize=false",
                    Map.of("schema", schemaJson, "schemaType", "AVRO"));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new EventBackendException("Schema registry rejected " + subject
                        + " (HTTP " + response.statusCode() + "): " + response.body());
            }
            int id = json.readTree(response.body()).path("id").asInt();
            registeredIds.put(subject, id);
            return id;
        }
    }

    public boolean isCompatible(String subject, String schemaJson) {
        HttpResponse<String> response = send("POST",
                "/compatibility/subjects/" + encode(subject) + "/versions/latest",
                Map.of("schema", schemaJson, "schemaType", "AVRO"));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new EventBackendException("Compatibility check failed for " + subject
                    + " (HTTP " + response.statusCode() + "): " + response.body());
        }
        return json.readTree(response.body()).path("is_compatible").asBoolean(false);
    }

    public String compatibility(String subject) {
        HttpResponse<String> response = send("GET", "/config/" + encode(subject), null);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new EventBackendException("Unable to read compatibility for " + subject
                    + " (HTTP " + response.statusCode() + "): " + response.body());
        }
        JsonNode body = json.readTree(response.body());
        if (body.has("compatibilityLevel")) {
            return body.path("compatibilityLevel").asText("");
        }
        return body.path("compatibility").asText("");
    }

    public Schema fetchSchema(int schemaId) {
        return schemasById.computeIfAbsent(schemaId, this::loadSchema);
    }

    private Schema loadSchema(int schemaId) {
        HttpResponse<String> response = send("GET", "/schemas/ids/" + schemaId, null);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new EventBackendException("Unable to fetch schema " + schemaId
                    + " (HTTP " + response.statusCode() + "): " + response.body());
        }
        String schemaJson = json.readTree(response.body()).path("schema").asText();
        return new Schema.Parser().parse(schemaJson);
    }

    private void configureBackward(String subject) {
        HttpResponse<String> response = send("PUT", "/config/" + encode(subject),
                Map.of("compatibility", "BACKWARD"));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new EventBackendException("Unable to set BACKWARD compatibility for " + subject
                    + " (HTTP " + response.statusCode() + "): " + response.body());
        }
    }

    private HttpResponse<String> send(String method, String path, Object body) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(TIMEOUT)
                    .header("Accept", "application/json");
            if (body != null) {
                builder.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            } else {
                builder.method(method, HttpRequest.BodyPublishers.noBody());
            }
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException error) {
            throw new EventBackendException("Schema registry call failed: " + method + " " + path, error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new EventBackendException("Schema registry call interrupted: " + method + " " + path, error);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
