package com.microdemo.bff;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/** HTTP client for downstream services over the ambient mesh. */
@Component
public class DownstreamClient {

    private final HttpClient http;
    private final ObjectMapper json;
    private final Duration timeout;
    private final Map<String, String> bases = new LinkedHashMap<>();

    public DownstreamClient(
            @Value("${bff.downstream.catalog-base-url}") String catalog,
            @Value("${bff.downstream.search-base-url}") String search,
            @Value("${bff.downstream.members-base-url}") String members,
            @Value("${bff.downstream.circulation-base-url}") String circulation,
            @Value("${bff.downstream.fines-base-url}") String fines,
            @Value("${bff.downstream.notifications-base-url}") String notifications,
            @Value("${bff.timeout-ms:5000}") long timeoutMs,
            ObjectMapper json) {
        this.timeout = Duration.ofMillis(timeoutMs);
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
        bases.put("catalog", trim(catalog));
        bases.put("search", trim(search));
        bases.put("members", trim(members));
        bases.put("circulation", trim(circulation));
        bases.put("fines", trim(fines));
        bases.put("notifications", trim(notifications));
    }

    public String baseUrl(String service) {
        String base = bases.get(service);
        if (base == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Unknown BFF service " + service);
        }
        return base;
    }

    public Response forward(String method, String service, String path, String query,
                            Map<String, String> headers, byte[] body) {
        String url = baseUrl(service) + path + (query == null || query.isBlank() ? "" : "?" + query);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(timeout);
        headers.forEach((name, value) -> {
            if (value != null && !value.isBlank()) {
                builder.header(name, value);
            }
        });
        if ("GET".equals(method) || "HEAD".equals(method)) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else if (body == null || body.length == 0) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofByteArray(body));
        }
        try {
            HttpResponse<byte[]> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            return new Response(response.statusCode(),
                    response.headers().firstValue("Content-Type").orElse(null),
                    response.body());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Downstream " + service + " call was interrupted");
        } catch (IOException error) {
            throw new ApiException(HttpStatus.BAD_GATEWAY,
                    "Downstream " + service + " is unavailable: " + error.getMessage());
        }
    }

    public JsonNode getJson(String service, String path, String authorizationHeader) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        if (authorizationHeader != null && !authorizationHeader.isBlank()) {
            headers.put("Authorization", authorizationHeader);
        }
        Response response = forward("GET", service, path, null, headers, null);
        if (response.status() < 200 || response.status() >= 300) {
            throw new ApiException(HttpStatus.BAD_GATEWAY,
                    "Downstream " + service + " returned HTTP " + response.status() + " for " + path);
        }
        try {
            return json.readTree(response.body());
        } catch (RuntimeException error) {
            throw new ApiException(HttpStatus.BAD_GATEWAY,
                    "Downstream " + service + " returned unreadable JSON for " + path);
        }
    }

    private static String trim(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    public record Response(int status, String contentType, byte[] body) {
    }
}
