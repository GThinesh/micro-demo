package com.microdemo.bff;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Consumer-driven Pact contract checks for BFF -> downstream REST services.
 * Reads the shared contracts in contracts/pact/bff-*-service.json, serves the
 * contract responses from a mock provider, and verifies the BFF downstream
 * client sends the contracted method/path/headers and accepts the response.
 */
class BffPactContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private record Interaction(String service, String method, String path, String query,
                               JsonNode request, JsonNode response, int status, String body) {
    }

    private List<Interaction> interactions() throws IOException {
        List<Interaction> result = new ArrayList<>();
        Path dir = Path.of("..", "..", "contracts", "pact");
        try (var files = Files.list(dir)) {
            for (Path file : files.filter(path -> path.getFileName().toString().startsWith("bff-")).sorted().toList()) {
                JsonNode contract = JSON.readTree(Files.readString(file));
                assertThat(contract.path("consumer").path("name").asText()).isEqualTo("bff");
                String provider = contract.path("provider").path("name").asText();
                assertThat(provider).endsWith("-service");
                String service = provider.substring(0, provider.length() - "-service".length());
                for (JsonNode interaction : contract.path("interactions")) {
                    String rawPath = interaction.path("request").path("path").asText();
                    String path = rawPath;
                    String query = "";
                    int question = rawPath.indexOf('?');
                    if (question >= 0) {
                        path = rawPath.substring(0, question);
                        query = rawPath.substring(question + 1);
                    }
                    result.add(new Interaction(
                            service,
                            interaction.path("request").path("method").asText(),
                            path,
                            query,
                            interaction.path("request"),
                            interaction.path("response"),
                            interaction.path("response").path("status").asInt(),
                            JSON.writeValueAsString(interaction.path("response").path("body"))));
                }
            }
        }
        return result;
    }

    @Test
    void bffDownstreamClientHonorsRestPactContracts() throws Exception {
        List<Interaction> interactions = interactions();
        assertThat(interactions).hasSizeGreaterThanOrEqualTo(6);
        AtomicReference<Interaction> current = new AtomicReference<>();
        AtomicReference<String> receivedMethod = new AtomicReference<>();
        AtomicReference<String> receivedPath = new AtomicReference<>();
        AtomicReference<Map<String, String>> receivedHeaders = new AtomicReference<>(Map.of());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> respond(exchange, current.get(), receivedMethod, receivedPath,
                receivedHeaders));
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            DownstreamClient client = new DownstreamClient(base + "/catalog", base + "/search",
                    base + "/members", base + "/circulation", base + "/fines", base + "/notifications",
                    4000, JSON);
            for (Interaction interaction : interactions) {
                current.set(interaction);
                String servicePrefix = "/api/" + interaction.service();
                assertThat(interaction.path()).startsWith(servicePrefix);
                String relative = interaction.path().substring(servicePrefix.length());
                Map<String, String> headers = new LinkedHashMap<>();
                headers.put("Accept", "application/json");
                JsonNode contractHeaders = interaction.request().path("headers");
                if (contractHeaders.isObject()) {
                    contractHeaders.properties().forEach(entry -> {
                        String name = entry.getKey();
                        String value = entry.getValue().asText();
                        if ("Idempotency-Key".equalsIgnoreCase(name)) {
                            headers.put(name, value);
                        } else if ("Authorization".equalsIgnoreCase(name)) {
                            headers.put(name, value.replace("token", "test-token"));
                        }
                    });
                }
                byte[] body = "POST".equals(interaction.method())
                        ? "{\"bookId\":\"book-1\"}".getBytes(StandardCharsets.UTF_8)
                        : null;
                DownstreamClient.Response response = client.forward(interaction.method(),
                        interaction.service(), relative, interaction.query(), headers, body);
                assertThat(response.status()).as(interaction.path()).isEqualTo(interaction.status());
                assertThat(response.contentType()).contains("application/json");
                JsonNode parsed = JSON.readTree(response.body());
                JsonNode expectedBody = interaction.response().path("body");
                if (expectedBody.isArray()) {
                    assertThat(parsed.isArray()).isTrue();
                    assertThat(parsed.size()).isEqualTo(expectedBody.size());
                    if (expectedBody.size() > 0) {
                        expectedBody.get(0).properties().forEach(field ->
                                assertThat(parsed.get(0).has(field.getKey()))
                                        .as("field " + field.getKey()).isTrue());
                    }
                } else if (expectedBody.isObject()) {
                    assertThat(parsed.isObject()).isTrue();
                    expectedBody.properties().forEach(field ->
                            assertThat(parsed.has(field.getKey()))
                                    .as("field " + field.getKey()).isTrue());
                }
                assertThat(receivedMethod.get()).isEqualTo(interaction.method());
                assertThat(receivedPath.get()).isEqualTo(interaction.path().substring("/api".length()));
                if (contractHeaders.isObject() && contractHeaders.has("Authorization")) {
                    assertThat(receivedHeaders.get().get("Authorization")).isEqualTo("Bearer test-token");
                }
                if ("POST".equals(interaction.method())) {
                    assertThat(receivedHeaders.get().get("Idempotency-Key")).isEqualTo("key-1");
                }
            }
        } finally {
            server.stop(0);
        }
    }

    private static void respond(HttpExchange exchange, Interaction interaction,
                                AtomicReference<String> receivedMethod, AtomicReference<String> receivedPath,
                                AtomicReference<Map<String, String>> receivedHeaders) throws IOException {
        receivedMethod.set(exchange.getRequestMethod());
        receivedPath.set(exchange.getRequestURI().getPath());
        Map<String, String> headers = new LinkedHashMap<>();
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (auth != null) {
            headers.put("Authorization", auth);
        }
        String idem = exchange.getRequestHeaders().getFirst("Idempotency-Key");
        if (idem != null) {
            headers.put("Idempotency-Key", idem);
        }
        receivedHeaders.set(headers);
        byte[] bytes = interaction.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(interaction.status(), bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
