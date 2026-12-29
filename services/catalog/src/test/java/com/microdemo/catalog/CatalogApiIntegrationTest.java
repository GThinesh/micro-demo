package com.microdemo.catalog;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class CatalogApiIntegrationTest {

    private static final String CLEAN_CODE_ID = "11111111-1111-1111-1111-111111111111";
    private static final String LIBRARY_BOOK_ID = "44444444-4444-4444-4444-444444444444";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16.16-alpine")
            .withDatabaseName("catalog")
            .withUsername("catalog")
            .withPassword("catalog");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @LocalServerPort
    int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + "/api/catalog" + path);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode parse(HttpResponse<String> response) throws Exception {
        return json.readTree(response.body());
    }

    @Test
    void seededCatalogIsListedWithAvailability() throws Exception {
        HttpResponse<String> response = get("/books");

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode books = parse(response);
        assertThat(books.isArray()).isTrue();
        JsonNode cleanCode = findBook(books, "Clean Code");
        assertThat(cleanCode.path("totalCopies").asInt()).isEqualTo(3);
        assertThat(cleanCode.path("availableCopies").asInt()).isEqualTo(2);
        JsonNode libraryBook = findBook(books, "The Library Book");
        assertThat(libraryBook.path("totalCopies").asInt()).isEqualTo(2);
        assertThat(libraryBook.path("availableCopies").asInt()).isEqualTo(0);
    }

    @Test
    void bookDetailListsCopiesAndAvailability() throws Exception {
        HttpResponse<String> response = get("/books/" + CLEAN_CODE_ID);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode detail = parse(response);
        assertThat(detail.path("title").asText()).isEqualTo("Clean Code");
        assertThat(detail.path("copies")).hasSize(3);
        long available = 0;
        for (JsonNode copy : detail.path("copies")) {
            if (copy.path("available").asBoolean()) {
                available++;
            }
        }
        assertThat(available).isEqualTo(2);
        assertThat(detail.path("availableCopies").asInt()).isEqualTo(2);
        assertThat(detail.path("totalCopies").asInt()).isEqualTo(3);
    }

    @Test
    void createEditBookAndManageCopies() throws Exception {
        String isbn = "9780321125217";
        HttpResponse<String> created = send("POST", "/books", """
                {
                  "title": "Domain-Driven Design",
                  "author": "Eric Evans",
                  "isbn": "%s",
                  "subject": "Software Engineering",
                  "description": "Tackling complexity in the heart of software"
                }
                """.formatted(isbn));
        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode book = parse(created);
        String bookId = book.path("id").asText();
        assertThat(book.path("title").asText()).isEqualTo("Domain-Driven Design");
        assertThat(book.path("totalCopies").asInt()).isEqualTo(3);
        assertThat(book.path("availableCopies").asInt()).isEqualTo(3);
        assertThat(book.path("copies")).hasSize(3);

        String barcode = "DDD-" + UUID.randomUUID();
        HttpResponse<String> addedCopy = send("POST", "/books/" + bookId + "/copies",
                "{\"barcode\":\"" + barcode + "\"}");
        assertThat(addedCopy.statusCode()).isEqualTo(201);
        JsonNode copy = parse(addedCopy);
        String copyId = copy.path("id").asText();
        assertThat(copy.path("available").asBoolean()).isTrue();

        HttpResponse<String> edited = send("PUT", "/books/" + bookId, """
                {
                  "title": "Domain-Driven Design (Blue Book)",
                  "author": "Eric Evans",
                  "isbn": "%s",
                  "subject": "Software Engineering",
                  "description": "Updated edition"
                }
                """.formatted(isbn));
        assertThat(edited.statusCode()).isEqualTo(200);
        assertThat(parse(edited).path("title").asText()).isEqualTo("Domain-Driven Design (Blue Book)");

        HttpResponse<String> updatedCopy = send("PUT", "/books/" + bookId + "/copies/" + copyId,
                "{\"barcode\":\"" + barcode + "\",\"available\":false}");
        assertThat(updatedCopy.statusCode()).isEqualTo(200);
        assertThat(parse(updatedCopy).path("available").asBoolean()).isFalse();

        JsonNode detail = parse(get("/books/" + bookId));
        assertThat(detail.path("availableCopies").asInt()).isEqualTo(3);
        assertThat(detail.path("totalCopies").asInt()).isEqualTo(4);

        JsonNode copies = parse(get("/books/" + bookId + "/copies"));
        assertThat(copies.isArray()).isTrue();
        assertThat(copies).hasSize(4);

        JsonNode listed = parse(get("/books"));
        assertThat(findBook(listed, "Domain-Driven Design (Blue Book)").path("author").asText())
                .isEqualTo("Eric Evans");
    }

    @Test
    void rejectsInvalidAndDuplicateInput() throws Exception {
        HttpResponse<String> invalid = send("POST", "/books", """
                {"title":"","author":"","isbn":"nope","subject":"","description":""}
                """);
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat(parse(invalid).path("errors").has("title")).isTrue();

        HttpResponse<String> duplicateIsbn = send("POST", "/books", """
                {"title":"Another Book","author":"Someone","isbn":"9780132350884","subject":"Software"}
                """);
        assertThat(duplicateIsbn.statusCode()).isEqualTo(409);

        HttpResponse<String> missing = get("/books/" + UUID.randomUUID());
        assertThat(missing.statusCode()).isEqualTo(404);

        HttpResponse<String> duplicateBarcode = send("POST", "/books/" + CLEAN_CODE_ID + "/copies",
                "{\"barcode\":\"CC-001\"}");
        assertThat(duplicateBarcode.statusCode()).isEqualTo(409);

        HttpResponse<String> dashesOnly = send("POST", "/books", """
                {"title":"Dashes","author":"Someone","isbn":"----------","subject":"Software"}
                """);
        assertThat(dashesOnly.statusCode()).isEqualTo(400);

        HttpResponse<String> badChecksum = send("POST", "/books", """
                {"title":"Bad Checksum","author":"Someone","isbn":"9780132350885","subject":"Software"}
                """);
        assertThat(badChecksum.statusCode()).isEqualTo(400);

        HttpResponse<String> malformedId = get("/books/not-a-uuid");
        assertThat(malformedId.statusCode()).isEqualTo(400);

        HttpResponse<String> copyOnMissingBook = send("POST", "/books/" + UUID.randomUUID() + "/copies",
                "{\"barcode\":\"MISSING-1\"}");
        assertThat(copyOnMissingBook.statusCode()).isEqualTo(404);

        HttpResponse<String> missingCopy = send("PUT", "/books/" + CLEAN_CODE_ID + "/copies/" + UUID.randomUUID(),
                "{\"barcode\":\"CC-999\",\"available\":true}");
        assertThat(missingCopy.statusCode()).isEqualTo(404);

        HttpResponse<String> copiesOfMissingBook = get("/books/" + UUID.randomUUID() + "/copies");
        assertThat(copiesOfMissingBook.statusCode()).isEqualTo(404);
    }

    @Test
    void openApiDocumentationIsPublishedAs31() throws Exception {
        HttpResponse<String> response = get("/v3/api-docs");

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode doc = parse(response);
        assertThat(doc.path("openapi").asText()).startsWith("3.1");
        assertThat(doc.path("paths").has("/books")).isTrue();
    }

    private JsonNode findBook(JsonNode books, String title) {
        for (JsonNode book : books) {
            if (title.equals(book.path("title").asText())) {
                return book;
            }
        }
        throw new AssertionError("Book not found in catalog: " + title);
    }
}
