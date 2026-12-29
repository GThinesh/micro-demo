package com.microdemo.search;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-process stub of Catalog's public REST API used as the rebuild source.
 */
final class CatalogStub {

    private final HttpServer server;
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, StubBook> books = new LinkedHashMap<>();
    private final AtomicLong detailDelayMillis = new AtomicLong();
    private final AtomicBoolean failDetails = new AtomicBoolean();

    CatalogStub() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::handle);
            server.start();
        } catch (IOException error) {
            throw new IllegalStateException("Unable to start Catalog stub", error);
        }
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/api/catalog";
    }

    synchronized void reset() {
        books.clear();
        detailDelayMillis.set(0);
        failDetails.set(false);
    }

    synchronized void addBook(StubBook book) {
        books.put(book.id().toString(), book);
    }

    synchronized void removeBook(UUID id) {
        books.remove(id.toString());
    }

    void setDetailDelayMillis(long millis) {
        detailDelayMillis.set(millis);
    }

    void setFailDetails(boolean fail) {
        failDetails.set(fail);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String prefix = "/api/catalog/books";
        if (!path.startsWith(prefix)) {
            respond(exchange, 404, Map.of("detail", "not found"));
            return;
        }
        String suffix = path.substring(prefix.length());
        if (suffix.isEmpty() || suffix.equals("/")) {
            respond(exchange, 200, summaries());
            return;
        }
        if (failDetails.get()) {
            respond(exchange, 500, Map.of("detail", "catalog failure"));
            return;
        }
        long delay = detailDelayMillis.get();
        if (delay > 0) {
            try {
                Thread.sleep(delay);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
        String id = suffix.substring(1);
        StubBook book;
        synchronized (this) {
            book = books.get(id);
        }
        if (book == null) {
            respond(exchange, 404, Map.of("detail", "Book not found"));
            return;
        }
        respond(exchange, 200, detail(book));
    }

    private synchronized List<Map<String, Object>> summaries() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (StubBook book : books.values()) {
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("id", book.id().toString());
            summary.put("title", book.title());
            summary.put("author", book.author());
            summary.put("isbn", book.isbn());
            summary.put("subject", book.subject());
            summary.put("totalCopies", book.copies().size());
            long available = book.copies().stream().filter(StubCopy::available).count();
            summary.put("availableCopies", (int) available);
            result.add(summary);
        }
        return result;
    }

    private static Map<String, Object> detail(StubBook book) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("id", book.id().toString());
        detail.put("title", book.title());
        detail.put("author", book.author());
        detail.put("isbn", book.isbn());
        detail.put("subject", book.subject());
        detail.put("description", book.description());
        detail.put("totalCopies", book.copies().size());
        long available = book.copies().stream().filter(StubCopy::available).count();
        detail.put("availableCopies", (int) available);
        List<Map<String, Object>> copies = new ArrayList<>();
        for (StubCopy copy : book.copies()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", copy.id().toString());
            entry.put("barcode", copy.barcode());
            entry.put("available", copy.available());
            copies.add(entry);
        }
        detail.put("copies", copies);
        detail.put("createdAt", "2026-01-01T00:00:00Z");
        detail.put("updatedAt", "2026-01-01T00:00:00Z");
        return detail;
    }

    private void respond(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = json.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    record StubCopy(UUID id, String barcode, boolean available) {
    }

    record StubBook(UUID id, String title, String author, String isbn, String subject,
                    String description, List<StubCopy> copies) {
    }
}
