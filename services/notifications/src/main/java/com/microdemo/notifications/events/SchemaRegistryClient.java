package com.microdemo.notifications.events;

import org.apache.avro.Schema;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class SchemaRegistryClient {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final String baseUrl;
    private final ObjectMapper json;
    private final HttpClient http;
    private final Map<Integer, Schema> schemasById = new ConcurrentHashMap<>();

    public SchemaRegistryClient(@Value("${notifications.events.schema-registry-url}") String baseUrl,
                                ObjectMapper json) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    }

    public Schema fetchSchema(int schemaId) {
        Schema cached = schemasById.get(schemaId);
        if (cached != null) {
            return cached;
        }
        HttpResponse<String> response = send("/schemas/ids/" + schemaId);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new EventBackendException("Unable to fetch schema " + schemaId
                    + " (HTTP " + response.statusCode() + "): " + response.body());
        }
        String schemaJson = json.readTree(response.body()).path("schema").asText();
        Schema schema = new Schema.Parser().parse(schemaJson);
        schemasById.put(schemaId, schema);
        return schema;
    }

    private HttpResponse<String> send(String path) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(TIMEOUT)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException error) {
            throw new EventBackendException("Schema registry call failed: GET " + path, error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new EventBackendException("Schema registry call interrupted: GET " + path, error);
        }
    }
}
