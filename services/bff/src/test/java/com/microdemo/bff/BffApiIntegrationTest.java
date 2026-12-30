package com.microdemo.bff;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BffApiIntegrationTest {

    private static final HttpServer STUB = startStub();
    private static final Map<String, String> LAST_REQUESTS = new ConcurrentHashMap<>();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        String base = "http://127.0.0.1:" + STUB.getAddress().getPort();
        registry.add("bff.jwk-set-uri", BffTestTokens::jwksUri);
        registry.add("bff.issuer", () -> BffTestTokens.ISSUER);
        registry.add("bff.downstream.catalog-base-url", () -> base + "/catalog");
        registry.add("bff.downstream.search-base-url", () -> base + "/search");
        registry.add("bff.downstream.members-base-url", () -> base + "/members");
        registry.add("bff.downstream.circulation-base-url", () -> base + "/circulation");
        registry.add("bff.downstream.fines-base-url", () -> base + "/fines");
        registry.add("bff.downstream.notifications-base-url", () -> base + "/notifications");
    }

    @LocalServerPort
    int port;

    @Autowired
    ObjectMapper json;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void clearRequests() {
        LAST_REQUESTS.clear();
    }

    @AfterAll
    static void stopStub() {
        STUB.stop(0);
    }

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", BffApiIntegrationTest::handle);
            server.start();
            return server;
        } catch (IOException error) {
            throw new IllegalStateException("Unable to start BFF stub", error);
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        byte[] body = exchange.getRequestBody().readAllBytes();
        LAST_REQUESTS.put("method", method);
        LAST_REQUESTS.put("path", path);
        LAST_REQUESTS.put("authorization", nullToEmpty(exchange.getRequestHeaders().getFirst("Authorization")));
        LAST_REQUESTS.put("idempotency", nullToEmpty(exchange.getRequestHeaders().getFirst("Idempotency-Key")));
        LAST_REQUESTS.put("body", new String(body, java.nio.charset.StandardCharsets.UTF_8));
        if ("GET".equals(method) && "/catalog/books".equals(path)) {
            respond(exchange, 200, """
                    [{"id":"book-1","title":"Clean Code","author":"Robert Martin","availableCopies":2,
                      "totalCopies":3,"coverUrl":"/api/catalog/books/book-1/cover"}]
                    """);
            return;
        }
        if ("GET".equals(method) && "/catalog/books/book-1".equals(path)) {
            respond(exchange, 200, """
                    {"id":"book-1","title":"Clean Code","author":"Robert Martin","availableCopies":2,
                     "totalCopies":3,"copies":[],"coverUrl":"/api/catalog/books/book-1/cover"}
                    """);
            return;
        }
        if ("GET".equals(method) && "/circulation/loans".equals(path)) {
            respond(exchange, 200, """
                    [{"id":"loan-1","bookId":"book-1","status":"ACTIVE"},
                     {"id":"loan-2","bookId":"book-2","status":"RETURNED"}]
                    """);
            return;
        }
        if ("GET".equals(method) && "/circulation/holds".equals(path)) {
            respond(exchange, 200, """
                    [{"id":"hold-1","bookId":"book-1","status":"WAITING","position":1},
                     {"id":"hold-2","bookId":"book-3","status":"READY","position":null}]
                    """);
            return;
        }
        if ("GET".equals(method) && "/fines/me".equals(path)) {
            respond(exchange, 200, """
                    {"memberId":"m-1","fines":[],"totalOutstanding":15,"currency":"INR"}
                    """);
            return;
        }
        if ("GET".equals(method) && "/notifications/me".equals(path)) {
            respond(exchange, 200, """
                    {"memberId":"m-1","username":"member1","unreadCount":6,"notifications":[
                     {"id":"n1","title":"A"},{"id":"n2","title":"B"},{"id":"n3","title":"C"},
                     {"id":"n4","title":"D"},{"id":"n5","title":"E"},{"id":"n6","title":"F"}]}
                    """);
            return;
        }
        if ("POST".equals(method) && "/circulation/loans".equals(path)) {
            respond(exchange, 201, "{\"id\":\"loan-new\",\"status\":\"ACTIVE\"}");
            return;
        }
        if ("GET".equals(method) && "/members/me".equals(path)) {
            respond(exchange, 200, "{\"id\":\"m-1\",\"username\":\"member1\"}");
            return;
        }
        if ("GET".equals(method) && "/search/books".equals(path)) {
            respond(exchange, 200, "{\"query\":\"clean\",\"hits\":[],\"estimatedTotalHits\":0,\"limit\":10}");
            return;
        }
        respond(exchange, 404, "{\"detail\":\"not found\"}");
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private HttpResponse<String> send(String method, String path, String token,
                                      Map<String, String> headers, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/bff" + path))
                .header("Content-Type", "application/json");
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofString(body));
        }
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        headers.forEach(builder::header);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode parse(HttpResponse<String> response) {
        return json.readTree(response.body());
    }

    @Test
    void homeAggregatesBooksLoansHoldsFinesAndNotificationsFromFourServices() throws Exception {
        HttpResponse<String> anonymous = send("GET", "/home", null, Map.of(), null);
        assertThat(anonymous.statusCode()).as("body=%s", anonymous.body()).isEqualTo(200);
        JsonNode anonBody = parse(anonymous);
        assertThat(anonBody.path("authenticated").asBoolean()).isFalse();
        assertThat(anonBody.path("books")).hasSize(1);
        assertThat(anonBody.path("books").get(0).path("coverUrl").asText())
                .isEqualTo("/api/bff/catalog/books/book-1/cover");
        assertThat(anonBody.path("loans")).isEmpty();
        assertThat(anonBody.path("holds")).isEmpty();

        HttpResponse<String> response = send("GET", "/home", BffTestTokens.memberToken(), Map.of(), null);
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
        JsonNode body = parse(response);
        assertThat(body.path("authenticated").asBoolean()).isTrue();
        assertThat(body.path("member").path("username").asText()).isEqualTo("member1");
        assertThat(body.path("books").get(0).path("title").asText()).isEqualTo("Clean Code");
        assertThat(body.path("loans")).hasSize(2);
        assertThat(body.path("holds")).hasSize(2);
        assertThat(body.path("fines").path("totalOutstanding").asLong()).isEqualTo(15);
        assertThat(body.path("notifications").path("unreadCount").asInt()).isEqualTo(6);
        assertThat(LAST_REQUESTS.get("authorization")).startsWith("Bearer ");
    }

    @Test
    void bookDetailCombinesAvailabilityMemberLoansHoldsFinesAndRecentNotifications() throws Exception {
        HttpResponse<String> response = send("GET", "/books/book-1", BffTestTokens.memberToken(),
                Map.of(), null);
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
        JsonNode body = parse(response);
        assertThat(body.path("book").path("title").asText()).isEqualTo("Clean Code");
        assertThat(body.path("book").path("coverUrl").asText())
                .isEqualTo("/api/bff/catalog/books/book-1/cover");
        assertThat(body.path("availability").path("availableCopies").asInt()).isEqualTo(2);
        assertThat(body.path("availability").path("totalCopies").asInt()).isEqualTo(3);
        assertThat(body.path("loans")).hasSize(1);
        assertThat(body.path("loans").get(0).path("id").asText()).isEqualTo("loan-1");
        assertThat(body.path("holds")).hasSize(1);
        assertThat(body.path("holds").get(0).path("id").asText()).isEqualTo("hold-1");
        assertThat(body.path("fines").path("totalOutstanding").asLong()).isEqualTo(15);
        assertThat(body.path("notifications")).hasSize(5);
        assertThat(body.path("notifications").get(0).path("id").asText()).isEqualTo("n1");
        assertThat(body.path("authenticated").asBoolean()).isTrue();

        HttpResponse<String> anon = send("GET", "/books/book-1", null, Map.of(), null);
        assertThat(anon.statusCode()).isEqualTo(200);
        JsonNode anonBody = parse(anon);
        assertThat(anonBody.path("authenticated").asBoolean()).isFalse();
        assertThat(anonBody.path("loans")).isEmpty();
        assertThat(anonBody.path("holds")).isEmpty();
    }

    @Test
    void proxyForwardsAuthAndIdempotencyHeadersAndValidatesJwt() throws Exception {
        HttpResponse<String> publicRead = send("GET", "/catalog/books", null, Map.of(), null);
        assertThat(publicRead.statusCode()).isEqualTo(200);
        assertThat(parse(publicRead).get(0).path("coverUrl").asText())
                .isEqualTo("/api/bff/catalog/books/book-1/cover");

        HttpResponse<String> search = send("GET", "/search/books?q=clean", null, Map.of(), null);
        assertThat(search.statusCode()).isEqualTo(200);
        assertThat(parse(search).path("query").asText()).isEqualTo("clean");

        HttpResponse<String> membersMe = send("GET", "/members/me", BffTestTokens.memberToken(),
                Map.of(), null);
        assertThat(membersMe.statusCode()).isEqualTo(200);

        HttpResponse<String> anonymousWrite = send("POST", "/circulation/loans", null, Map.of(),
                "{\"bookId\":\"book-1\"}");
        assertThat(anonymousWrite.statusCode()).isEqualTo(401);

        HttpResponse<String> invalidToken = send("POST", "/circulation/loans", "not-a-jwt", Map.of(),
                "{\"bookId\":\"book-1\"}");
        assertThat(invalidToken.statusCode()).isEqualTo(401);

        HttpResponse<String> write = send("POST", "/circulation/loans", BffTestTokens.memberToken(),
                Map.of("Idempotency-Key", "bff-key-1"), "{\"bookId\":\"book-1\"}");
        assertThat(write.statusCode()).as("body=%s", write.body()).isEqualTo(201);
        assertThat(parse(write).path("id").asText()).isEqualTo("loan-new");
        assertThat(LAST_REQUESTS.get("path")).isEqualTo("/circulation/loans");
        assertThat(LAST_REQUESTS.get("authorization")).startsWith("Bearer ");
        assertThat(LAST_REQUESTS.get("idempotency")).isEqualTo("bff-key-1");
        assertThat(LAST_REQUESTS.get("body")).contains("book-1");

        HttpResponse<String> badToken = send("GET", "/home", "not-a-jwt", Map.of(), null);
        assertThat(badToken.statusCode()).isEqualTo(401);

        assertThat(send("GET", "/members/internal/x", BffTestTokens.memberToken(), Map.of(), null)
                .statusCode()).isEqualTo(404);
        assertThat(send("GET", "/catalog/unknown", null, Map.of(), null).statusCode()).isEqualTo(404);
    }
}
