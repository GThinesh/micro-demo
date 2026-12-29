package com.microdemo.search;

import com.microdemo.search.events.CatalogEventConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.redpanda.RedpandaContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SearchApiIntegrationTest {

    private static final String MEILI_KEY = "search-test-master-key-0123456789";
    private static final UUID CLEAN_CODE_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID DDIA_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID PRAGMATIC_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final CatalogStub CATALOG = new CatalogStub();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16.16-alpine")
            .withDatabaseName("search")
            .withUsername("search")
            .withPassword("search");

    @Container
    static final RedpandaContainer REDPANDA = new RedpandaContainer(
            DockerImageName.parse("docker.io/redpandadata/redpanda:v25.3.18")
                    .asCompatibleSubstituteFor("docker.redpanda.com/redpandadata/redpanda"));

    @Container
    static final GenericContainer<?> MEILISEARCH = new GenericContainer<>(
            DockerImageName.parse("docker.io/getmeili/meilisearch:v1.60.2"))
            .withExposedPorts(7700)
            .withEnv("MEILI_MASTER_KEY", MEILI_KEY)
            .withEnv("MEILI_ENV", "production")
            .withEnv("MEILI_NO_ANALYTICS", "true")
            .waitingFor(Wait.forHttp("/health").forPort(7700).forStatusCode(200));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", TestTokens::jwksUri);
        registry.add("search.events.kafka-bootstrap-servers", SearchApiIntegrationTest::bootstrapServers);
        registry.add("search.events.schema-registry-url", REDPANDA::getSchemaRegistryAddress);
        registry.add("search.events.poll-interval-ms", () -> "100");
        registry.add("search.lag.refresh-interval-ms", () -> "200");
        registry.add("search.meilisearch.url",
                () -> "http://" + MEILISEARCH.getHost() + ":" + MEILISEARCH.getMappedPort(7700));
        registry.add("search.meilisearch.api-key", () -> MEILI_KEY);
        registry.add("search.catalog.base-url", CATALOG::baseUrl);
        registry.add("search.rebuild.bootstrap-enabled", () -> "false");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    CatalogEventConsumer consumer;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();
    private final TestEvents events = new TestEvents(bootstrapServers(), schemaRegistry());

    private static String bootstrapServers() {
        return REDPANDA.getBootstrapServers().replace("PLAINTEXT://", "");
    }

    private static String schemaRegistry() {
        return REDPANDA.getSchemaRegistryAddress();
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + "/api/search" + path);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> send(String method, String path, String body, String bearerToken) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode parse(HttpResponse<String> response) {
        return json.readTree(response.body());
    }

    private double metric(String name) throws Exception {
        HttpResponse<String> response = get("/actuator/metrics/" + name);
        assertThat(response.statusCode()).isEqualTo(200);
        return parse(response).path("measurements").get(0).path("value").asDouble();
    }

    private JsonNode search(String query) throws Exception {
        HttpResponse<String> response = get("/books?q=" + java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8));
        assertThat(response.statusCode()).isEqualTo(200);
        return parse(response);
    }

    @Test
    void rebuildRecreatesIndexFromCatalogAndReportsObservableProgress() throws Exception {
        CATALOG.reset();
        CATALOG.addBook(new CatalogStub.StubBook(CLEAN_CODE_ID, "Clean Code", "Robert C. Martin",
                "9780132350884", "Software Engineering", "A handbook of agile software craftsmanship.",
                List.of(new CatalogStub.StubCopy(UUID.randomUUID(), "CC-001", true),
                        new CatalogStub.StubCopy(UUID.randomUUID(), "CC-002", true),
                        new CatalogStub.StubCopy(UUID.randomUUID(), "CC-003", false))));
        CATALOG.addBook(new CatalogStub.StubBook(DDIA_ID, "Designing Data-Intensive Applications",
                "Martin Kleppmann", "9781449373320", "Distributed Systems", "Big ideas behind reliable systems.",
                List.of(new CatalogStub.StubCopy(UUID.randomUUID(), "DDIA-001", true))));
        CATALOG.addBook(new CatalogStub.StubBook(PRAGMATIC_ID, "The Pragmatic Programmer",
                "Andrew Hunt and David Thomas", "9780135957059", "Software Engineering", "Journey to mastery.",
                List.of(new CatalogStub.StubCopy(UUID.randomUUID(), "PP-001", true),
                        new CatalogStub.StubCopy(UUID.randomUUID(), "PP-002", true))));
        CATALOG.setDetailDelayMillis(400);

        try {
            HttpResponse<String> started = send("POST", "/books/reindex", null, TestTokens.librarianToken());
            assertThat(started.statusCode()).isEqualTo(202);
            assertThat(parse(started).path("state").asText()).isEqualTo("RUNNING");

            boolean sawPartialProgress = false;
            JsonNode status = null;
            long deadline = System.currentTimeMillis() + 20_000;
            while (System.currentTimeMillis() < deadline) {
                HttpResponse<String> response = get("/books/reindex");
                assertThat(response.statusCode()).isEqualTo(200);
                status = parse(response);
                if ("RUNNING".equals(status.path("state").asText())
                        && status.path("phase").asText().equals("indexing")
                        && status.path("total").asInt() == 3
                        && status.path("processed").asInt() > 0
                        && status.path("processed").asInt() < 3) {
                    sawPartialProgress = true;
                }
                if ("COMPLETED".equals(status.path("state").asText())) {
                    break;
                }
                Thread.sleep(50);
            }
            assertThat(status).isNotNull();
            assertThat(status.path("state").asText()).isEqualTo("COMPLETED");
            assertThat(status.path("total").asInt()).isEqualTo(3);
            assertThat(status.path("processed").asInt()).isEqualTo(3);
            assertThat(status.path("startedAt").asText()).isNotBlank();
            assertThat(status.path("completedAt").asText()).isNotBlank();
            assertThat(sawPartialProgress).isTrue();

            JsonNode byTitle = search("Clean Code");
            assertThat(byTitle.path("hits")).hasSize(1);
            JsonNode hit = byTitle.path("hits").get(0);
            assertThat(hit.path("id").asText()).isEqualTo(CLEAN_CODE_ID.toString());
            assertThat(hit.path("title").asText()).isEqualTo("Clean Code");
            assertThat(hit.path("author").asText()).isEqualTo("Robert C. Martin");
            assertThat(hit.path("subject").asText()).isEqualTo("Software Engineering");
            assertThat(hit.path("isbn").asText()).isEqualTo("9780132350884");
            assertThat(hit.path("totalCopies").asInt()).isEqualTo(3);
            assertThat(hit.path("availableCopies").asInt()).isEqualTo(2);

            JsonNode byAuthor = search("Kleppmann");
            assertThat(byAuthor.path("hits")).hasSize(1);
            assertThat(byAuthor.path("hits").get(0).path("title").asText())
                    .isEqualTo("Designing Data-Intensive Applications");

            JsonNode bySubject = search("Distributed Systems");
            assertThat(bySubject.path("hits")).hasSize(1);
            assertThat(bySubject.path("hits").get(0).path("id").asText()).isEqualTo(DDIA_ID.toString());

            JsonNode blank = search("   ");
            assertThat(blank.path("hits")).isEmpty();
            assertThat(blank.path("query").asText()).isEmpty();
        } finally {
            CATALOG.setDetailDelayMillis(0);
        }
    }

    @Test
    void rebuildRemovesDocumentsThatNoLongerExistInCatalog() throws Exception {
        CATALOG.reset();
        CATALOG.addBook(new CatalogStub.StubBook(CLEAN_CODE_ID, "Clean Code", "Robert C. Martin",
                "9780132350884", "Software Engineering", "Handbook.",
                List.of(new CatalogStub.StubCopy(UUID.randomUUID(), "CC-001", true))));
        HttpResponse<String> started = send("POST", "/books/reindex", null, TestTokens.librarianToken());
        assertThat(started.statusCode()).isEqualTo(202);
        awaitCondition(() -> "COMPLETED".equals(parse(get("/books/reindex")).path("state").asText()),
                Duration.ofSeconds(20));
        assertThat(search("Clean Code").path("hits")).hasSize(1);

        CATALOG.reset();
        HttpResponse<String> second = send("POST", "/books/reindex", null, TestTokens.librarianToken());
        assertThat(second.statusCode()).isEqualTo(202);
        awaitCondition(() -> "COMPLETED".equals(parse(get("/books/reindex")).path("state").asText()),
                Duration.ofSeconds(20));
        assertThat(search("Clean Code").path("hits")).isEmpty();
    }

    @Test
    void newBookFromCatalogEventBecomesSearchableAndUpdatesOnEdit() throws Exception {
        CATALOG.reset();
        UUID bookId = UUID.randomUUID();
        String title = "Obsidian Chronicle";
        String updatedTitle = "Crimson Atlas";
        events.publishBookEvent(UUID.randomUUID().toString(), "book.created", bookId, title,
                "Frank Event", "9780132350884", "Events");
        events.publishCopyEvent(UUID.randomUUID().toString(), "copy.created", bookId,
                UUID.randomUUID(), "EV-1", true);
        events.publishCopyEvent(UUID.randomUUID().toString(), "copy.created", bookId,
                UUID.randomUUID(), "EV-2", false);

        JsonNode found = awaitSearchHit(title, hit -> hit.path("id").asText().equals(bookId.toString())
                && hit.path("totalCopies").asInt() == 2
                && hit.path("availableCopies").asInt() == 1);
        assertThat(found.path("title").asText()).isEqualTo(title);
        assertThat(found.path("author").asText()).isEqualTo("Frank Event");
        assertThat(found.path("subject").asText()).isEqualTo("Events");
        assertThat(found.path("isbn").asText()).isEqualTo("9780132350884");
        assertThat(found.path("totalCopies").asInt()).isEqualTo(2);
        assertThat(found.path("availableCopies").asInt()).isEqualTo(1);

        assertThat(search("Frank Event").path("hits").get(0).path("id").asText()).isEqualTo(bookId.toString());
        assertThat(search("Events").path("hits").get(0).path("id").asText()).isEqualTo(bookId.toString());

        events.publishBookEvent(UUID.randomUUID().toString(), "book.updated", bookId, updatedTitle,
                "Frank Event", "9780132350884", "Events");
        awaitSearchHit(updatedTitle, hit -> hit.path("id").asText().equals(bookId.toString()));
        awaitCondition(() -> search(title).path("hits").isEmpty(), Duration.ofSeconds(10));
    }

    @Test
    void duplicateEventDeliveryDoesNotDuplicateOrCorruptDocument() throws Exception {
        CATALOG.reset();
        UUID bookId = UUID.randomUUID();
        String title = "Duplicate Delivery " + UUID.randomUUID();
        String bookEventId = UUID.randomUUID().toString();
        String copyEventId = UUID.randomUUID().toString();
        double producedBefore = metric("search.events.produced");

        events.publishBookEvent(bookEventId, "book.created", bookId, title,
                "Idempotent Author", "9780135957059", "Reliability");
        events.publishBookEvent(bookEventId, "book.created", bookId, title,
                "Idempotent Author", "9780135957059", "Reliability");
        UUID copyId = UUID.randomUUID();
        events.publishCopyEvent(copyEventId, "copy.created", bookId, copyId, "DUP-1", true);
        events.publishCopyEvent(copyEventId, "copy.created", bookId, copyId, "DUP-1", true);

        awaitCondition(() -> metric("search.events.produced") >= producedBefore + 4, Duration.ofSeconds(15));
        awaitCondition(() -> metric("search.index.lag") == 0, Duration.ofSeconds(15));

        JsonNode result = search(title);
        assertThat(result.path("hits")).hasSize(1);
        JsonNode hit = result.path("hits").get(0);
        assertThat(hit.path("id").asText()).isEqualTo(bookId.toString());
        assertThat(hit.path("totalCopies").asInt()).isEqualTo(1);
        assertThat(hit.path("availableCopies").asInt()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM processed_event WHERE event_id IN (:a, :b)")
                .param("a", bookEventId).param("b", copyEventId).query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void indexLagMetricIsVisibleAndCatchesUpWhenConsumerResumes() throws Exception {
        CATALOG.reset();
        consumer.stop();
        assertThat(consumer.isRunning()).isFalse();
        double producedBefore = metric("search.events.produced");

        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        String firstTitle = "Lagging Book One " + UUID.randomUUID();
        String secondTitle = "Lagging Book Two " + UUID.randomUUID();
        events.publishBookEvent(UUID.randomUUID().toString(), "book.created", firstId, firstTitle,
                "Lag Author", "9780132350884", "Lag");
        events.publishBookEvent(UUID.randomUUID().toString(), "book.created", secondId, secondTitle,
                "Lag Author", "9780132350884", "Lag");

        awaitCondition(() -> {
            try {
                return metric("search.events.produced") >= producedBefore + 2;
            } catch (Exception error) {
                return false;
            }
        }, Duration.ofSeconds(15));
        awaitCondition(() -> {
            try {
                return metric("search.index.lag") >= 2;
            } catch (Exception error) {
                return false;
            }
        }, Duration.ofSeconds(15));
        double lagBefore = metric("search.index.lag");
        assertThat(lagBefore).isGreaterThanOrEqualTo(2);

        consumer.start();
        awaitCondition(() -> {
            try {
                return metric("search.index.lag") == 0;
            } catch (Exception error) {
                return false;
            }
        }, Duration.ofSeconds(20));
        awaitSearchHit(firstTitle, hit -> hit.path("id").asText().equals(firstId.toString()));
        awaitSearchHit(secondTitle, hit -> hit.path("id").asText().equals(secondId.toString()));
        assertThat(metric("search.index.lag")).isZero();
    }

    @Test
    void reindexIsProtectedAndSearchValidationUsesProblemDetails() throws Exception {
        CATALOG.reset();
        CATALOG.addBook(new CatalogStub.StubBook(CLEAN_CODE_ID, "Clean Code", "Robert C. Martin",
                "9780132350884", "Software Engineering", "Handbook.",
                List.of(new CatalogStub.StubCopy(UUID.randomUUID(), "CC-001", true))));

        assertThat(send("POST", "/books/reindex", null, null).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/books/reindex", null, "not-a-jwt").statusCode()).isEqualTo(401);
        assertThat(send("POST", "/books/reindex", null, TestTokens.memberToken()).statusCode()).isEqualTo(403);
        assertThat(send("POST", "/books/reindex", null, TestTokens.tokenWithoutRealmAccess()).statusCode())
                .isEqualTo(403);

        HttpResponse<String> publicStatus = get("/books/reindex");
        assertThat(publicStatus.statusCode()).isEqualTo(200);
        assertThat(parse(publicStatus).has("state")).isTrue();

        assertThat(get("/books?q=clean&limit=abc").statusCode()).isEqualTo(400);
        assertThat(get("/books?q=clean&limit=0").statusCode()).isEqualTo(400);

        HttpResponse<String> librarian = send("POST", "/books/reindex", null, TestTokens.librarianToken());
        assertThat(librarian.statusCode()).isEqualTo(202);
        awaitCondition(() -> "COMPLETED".equals(parse(get("/books/reindex")).path("state").asText()),
                Duration.ofSeconds(20));
        HttpResponse<String> admin = send("POST", "/books/reindex", null, TestTokens.adminToken());
        assertThat(admin.statusCode()).isEqualTo(202);
        awaitCondition(() -> "COMPLETED".equals(parse(get("/books/reindex")).path("state").asText()),
                Duration.ofSeconds(20));
    }

    @Test
    void failedRebuildIsReportedAndSearchRemainsAvailable() throws Exception {
        CATALOG.reset();
        CATALOG.addBook(new CatalogStub.StubBook(CLEAN_CODE_ID, "Clean Code", "Robert C. Martin",
                "9780132350884", "Software Engineering", "Handbook.",
                List.of(new CatalogStub.StubCopy(UUID.randomUUID(), "CC-001", true))));
        CATALOG.setFailDetails(true);
        try {
            HttpResponse<String> started = send("POST", "/books/reindex", null, TestTokens.librarianToken());
            assertThat(started.statusCode()).isEqualTo(202);
            awaitCondition(() -> "FAILED".equals(parse(get("/books/reindex")).path("state").asText()),
                    Duration.ofSeconds(20));
            JsonNode failed = parse(get("/books/reindex"));
            assertThat(failed.path("phase").asText()).isEqualTo("failed");
            assertThat(failed.path("error").asText()).contains("500");
            assertThat(get("/books?q=clean").statusCode()).isEqualTo(200);
        } finally {
            CATALOG.setFailDetails(false);
        }
    }

    @Test
    void openApiDocumentationIsPublishedAs31() throws Exception {
        HttpResponse<String> response = get("/v3/api-docs");
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode doc = parse(response);
        assertThat(doc.path("openapi").asText()).startsWith("3.1");
        assertThat(doc.path("paths").has("/books")).isTrue();
        assertThat(doc.path("paths").has("/books/reindex")).isTrue();
    }

    private JsonNode awaitSearchHit(String query, Predicate<JsonNode> matcher) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            JsonNode response = search(query);
            for (JsonNode hit : response.path("hits")) {
                if (matcher.test(hit)) {
                    return hit;
                }
            }
            Thread.sleep(150);
        }
        throw new AssertionError("Expected search hit for '" + query + "' was not indexed in time");
    }

    private static void awaitCondition(ThrowingCondition condition, Duration timeout) throws Exception {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            if (condition.check()) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Condition not met within " + timeout);
    }

    @FunctionalInterface
    private interface ThrowingCondition {
        boolean check() throws Exception;
    }
}
