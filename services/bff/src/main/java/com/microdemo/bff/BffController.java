package com.microdemo.bff;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Backend-for-Frontend: aggregates catalog, circulation, fines and
 * notifications into dashboard and book-detail payloads, and proxies the
 * remaining SPA calls to downstream services over the mesh. JWTs are
 * validated here; writes require a valid bearer token and the Authorization
 * header is forwarded downstream.
 */
@RestController
public class BffController {

    private static final Map<String, String> PREFIX_REWRITES = Map.of(
            "/api/catalog/", "/api/bff/catalog/",
            "/api/search/", "/api/bff/search/",
            "/api/members/", "/api/bff/members/",
            "/api/circulation/", "/api/bff/circulation/",
            "/api/fines/", "/api/bff/fines/",
            "/api/notifications/", "/api/bff/notifications/");

    private final DownstreamClient downstream;
    private final BffAuth auth;
    private final ObjectMapper json;

    public BffController(DownstreamClient downstream, BffAuth auth, ObjectMapper json) {
        this.downstream = downstream;
        this.auth = auth;
        this.json = json;
    }

    @GetMapping("/home")
    public JsonNode home(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        Optional<BffAuth.Authenticated> authenticated = auth.optional(authorization);
        ObjectNode result = json.createObjectNode();
        result.set("books", node("catalog", "/books", authorization));
        ArrayNode loans = result.putArray("loans");
        ArrayNode holds = result.putArray("holds");
        ObjectNode member = result.putObject("member");
        if (authenticated.isPresent()) {
            JsonNode loanNodes = node("circulation", "/loans", authorization);
            JsonNode holdNodes = node("circulation", "/holds", authorization);
            JsonNode fines = node("fines", "/me", authorization);
            JsonNode notifications = node("notifications", "/me", authorization);
            result.set("loans", loanNodes);
            result.set("holds", holdNodes);
            result.set("fines", fines);
            result.set("notifications", notifications);
            member.put("username", authenticated.get().username());
            member.put("subject", authenticated.get().subject());
            result.put("authenticated", true);
        } else {
            result.putNull("fines");
            result.putNull("notifications");
            result.put("authenticated", false);
        }
        return result;
    }

    @GetMapping("/books/{id}")
    public JsonNode bookDetail(
            @PathVariable String id,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        Optional<BffAuth.Authenticated> authenticated = auth.optional(authorization);
        JsonNode book = node("catalog", "/books/" + id, authorization);
        ObjectNode result = json.createObjectNode();
        result.set("book", book);
        ObjectNode availability = result.putObject("availability");
        availability.put("totalCopies", book.path("totalCopies").asInt(0));
        availability.put("availableCopies", book.path("availableCopies").asInt(0));
        ArrayNode loans = result.putArray("loans");
        ArrayNode holds = result.putArray("holds");
        result.putNull("fines");
        result.putNull("notifications");
        if (authenticated.isPresent()) {
            result.set("loans", filterByBookId(
                    node("circulation", "/loans", authorization), id));
            result.set("holds", filterByBookId(
                    node("circulation", "/holds", authorization), id));
            result.set("fines", node("fines", "/me", authorization));
            JsonNode allNotifications = node("notifications", "/me", authorization);
            JsonNode notificationItems = allNotifications.path("notifications");
            result.set("notifications", notificationItems.isArray()
                    ? recent(notificationItems, 5)
                    : allNotifications);
            result.put("authenticated", true);
        } else {
            result.put("authenticated", false);
        }
        return result;
    }

    @RequestMapping(value = {
            "/catalog/**", "/search/**", "/members/**", "/circulation/**", "/fines/**", "/notifications/**"
    })
    public ResponseEntity<byte[]> proxy(HttpServletRequest request,
                                        @RequestHeader(value = HttpHeaders.AUTHORIZATION,
                                                required = false) String authorization,
                                        @RequestBody(required = false) byte[] body) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        String relative = uri.startsWith(context) ? uri.substring(context.length()) : uri;
        String[] segments = relative.split("/", 3);
        if (segments.length < 2 || segments[1].isBlank()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Not found");
        }
        String service = segments[1];
        String remaining = segments.length >= 3 ? "/" + segments[2] : "";
        if (remaining.startsWith("/internal") || remaining.contains("/internal/")) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Not found");
        }
        String method = request.getMethod();
        boolean readOnly = "GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method);
        if (readOnly) {
            auth.optional(authorization);
        } else {
            auth.required(authorization);
        }
        Map<String, String> headers = new LinkedHashMap<>();
        copyHeader(request, headers, HttpHeaders.AUTHORIZATION);
        copyHeader(request, headers, HttpHeaders.CONTENT_TYPE);
        copyHeader(request, headers, HttpHeaders.ACCEPT);
        copyHeader(request, headers, "Idempotency-Key");
        copyHeader(request, headers, "X-Correlation-ID");
        copyHeader(request, headers, "traceparent");
        DownstreamClient.Response response = downstream.forward(method, service, remaining,
                request.getQueryString(), headers, body);
        byte[] responseBody = rewriteUrls(response.body(), response.contentType());
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status());
        if (response.contentType() != null) {
            builder.header(HttpHeaders.CONTENT_TYPE, response.contentType());
        }
        return builder.body(responseBody);
    }

    private JsonNode node(String service, String path, String authorization) {
        JsonNode raw = downstream.getJson(service, path, authorization);
        byte[] rewritten = rewriteUrls(json.writeValueAsBytes(raw), "application/json");
        return json.readTree(rewritten);
    }

    private ArrayNode filterByBookId(JsonNode items, String bookId) {
        ArrayNode filtered = json.createArrayNode();
        if (items != null && items.isArray()) {
            for (JsonNode item : items) {
                if (bookId.equals(item.path("bookId").asText())) {
                    filtered.add(item);
                }
            }
        }
        return filtered;
    }

    private ArrayNode recent(JsonNode items, int limit) {
        ArrayNode result = json.createArrayNode();
        int count = 0;
        for (JsonNode item : items) {
            if (count++ >= limit) {
                break;
            }
            result.add(item);
        }
        return result;
    }

    private static void copyHeader(HttpServletRequest request, Map<String, String> headers, String name) {
        String value = request.getHeader(name);
        if (value != null && !value.isBlank()) {
            headers.put(name, value);
        }
    }

    private static byte[] rewriteUrls(byte[] body, String contentType) {
        if (body == null || body.length == 0 || contentType == null
                || !contentType.toLowerCase().contains("json")) {
            return body;
        }
        String text = new String(body, StandardCharsets.UTF_8);
        String rewritten = text;
        for (Map.Entry<String, String> entry : PREFIX_REWRITES.entrySet()) {
            rewritten = rewritten.replace(entry.getKey(), entry.getValue());
        }
        return rewritten.equals(text) ? body : rewritten.getBytes(StandardCharsets.UTF_8);
    }
}
