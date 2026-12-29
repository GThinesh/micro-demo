package com.microdemo.circulation;

import com.microdemo.circulation.events.CirculationEventSchema;
import com.microdemo.circulation.events.EventBackendException;
import com.microdemo.circulation.events.SchemaRegistryClient;
import com.microdemo.circulation.tools.CirculationEventVerifier;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.redpanda.RedpandaContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CirculationApiIntegrationTest {

    private static final UUID MEMBER1_ID = UUID.fromString("bbbbbbbb-1111-1111-1111-111111111111");
    private static final UUID MEMBER2_ID = UUID.fromString("cccccccc-2222-2222-2222-222222222222");
    private static final UUID SUSPENDED_ID = UUID.fromString("dddddddd-3333-3333-3333-333333333333");
    private static final UUID DELINQUENT_ID = UUID.fromString("eeeeeeee-4444-4444-4444-444444444444");
    private static final UUID FINE_MEMBER_ID = UUID.fromString("ffffffff-5555-5555-5555-555555555555");
    private static final UUID LIMIT_MEMBER_ID = UUID.fromString("abababab-6666-6666-6666-666666666666");

    private static final Map<String, StubMember> MEMBERS = Map.of(
            "member1", new StubMember(MEMBER1_ID, "member1", "ACTIVE"),
            "member2", new StubMember(MEMBER2_ID, "member2", "ACTIVE"),
            "member_suspended", new StubMember(SUSPENDED_ID, "member_suspended", "SUSPENDED"),
            "member_delinquent", new StubMember(DELINQUENT_ID, "member_delinquent", "DELINQUENT"),
            "member_fine", new StubMember(FINE_MEMBER_ID, "member_fine", "ACTIVE"),
            "member_limit", new StubMember(LIMIT_MEMBER_ID, "member_limit", "ACTIVE"));

    private static final Map<String, Long> FINES_OUTSTANDING = new java.util.concurrent.ConcurrentHashMap<>();
    private static final AtomicBoolean FINES_UNAVAILABLE = new AtomicBoolean();
    private static final AtomicBoolean MEMBERS_UNAVAILABLE = new AtomicBoolean();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final FakeCatalogGrpc CATALOG = FakeCatalogGrpc.start();
    private static final HttpServer STUB_HTTP = startStubHttpServer();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16.16-alpine")
            .withDatabaseName("circulation")
            .withUsername("circulation")
            .withPassword("circulation");

    @Container
    static final RedpandaContainer REDPANDA = new RedpandaContainer(
            DockerImageName.parse("docker.io/redpandadata/redpanda:v25.3.18")
                    .asCompatibleSubstituteFor("docker.redpanda.com/redpandadata/redpanda"));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", CirculationTestTokens::jwksUri);
        registry.add("circulation.members.base-url",
                () -> "http://127.0.0.1:" + STUB_HTTP.getAddress().getPort() + "/api/members");
        registry.add("circulation.catalog.rest-base-url",
                () -> "http://127.0.0.1:" + STUB_HTTP.getAddress().getPort() + "/api/catalog");
        registry.add("circulation.fines.base-url",
                () -> "http://127.0.0.1:" + STUB_HTTP.getAddress().getPort() + "/api/fines");
        registry.add("circulation.catalog.grpc-target", () -> "127.0.0.1:" + CATALOG.port());
        registry.add("circulation.events.kafka-bootstrap-servers", CirculationApiIntegrationTest::bootstrapServers);
        registry.add("circulation.events.schema-registry-url", REDPANDA::getSchemaRegistryAddress);
        registry.add("circulation.outbox.poll-interval-ms", () -> "200");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    CirculationEventSchema eventSchema;

    @Value("${circulation.events.schema-registry-url}")
    String schemaRegistryUrl;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    @AfterAll
    static void stopStubs() {
        MEMBERS_UNAVAILABLE.set(false);
        FINES_UNAVAILABLE.set(false);
        FINES_OUTSTANDING.clear();
        CATALOG.setUnavailable(false);
        CATALOG.stop();
        STUB_HTTP.stop(0);
    }

    private static String bootstrapServers() {
        return REDPANDA.getBootstrapServers().replace("PLAINTEXT://", "");
    }

    private static HttpServer startStubHttpServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", CirculationApiIntegrationTest::handleStub);
            server.start();
            return server;
        } catch (IOException error) {
            throw new IllegalStateException("Unable to start test stub HTTP server", error);
        }
    }

    private static void handleStub(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            if ("/api/members/me".equals(path)) {
                handleMemberMe(exchange);
                return;
            }
            if ("/api/fines/me/summary".equals(path)) {
                handleFinesSummary(exchange);
                return;
            }
            if (path.startsWith("/api/catalog/books/")) {
                String bookId = path.substring("/api/catalog/books/".length());
                String title = "Stub Book " + bookId.substring(0, Math.min(8, bookId.length()));
                respond(exchange, 200, JSON.writeValueAsString(Map.of(
                        "id", bookId, "title", title, "author", "Stub Author")));
                return;
            }
            respond(exchange, 404, "{\"detail\":\"not found\"}");
        } catch (RuntimeException error) {
            respond(exchange, 500, "{\"detail\":\"stub error\"}");
        }
    }

    private static void handleMemberMe(HttpExchange exchange) throws IOException {
        if (MEMBERS_UNAVAILABLE.get()) {
            respond(exchange, 503, "{\"detail\":\"members unavailable\"}");
            return;
        }
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            respond(exchange, 401, "{\"detail\":\"missing token\"}");
            return;
        }
        String username = jwtUsername(authorization.substring(7));
        StubMember member = username == null ? null : MEMBERS.get(username);
        if (member == null) {
            respond(exchange, 404, "{\"detail\":\"no member profile\"}");
            return;
        }
        respond(exchange, 200, JSON.writeValueAsString(Map.of(
                "id", member.id().toString(),
                "username", member.username(),
                "displayName", member.username(),
                "status", member.status())));
    }

    private static void handleFinesSummary(HttpExchange exchange) throws IOException {
        if (FINES_UNAVAILABLE.get()) {
            respond(exchange, 503, "{\"detail\":\"fines unavailable\"}");
            return;
        }
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            respond(exchange, 401, "{\"detail\":\"missing token\"}");
            return;
        }
        String username = jwtUsername(authorization.substring(7));
        if (username == null || !MEMBERS.containsKey(username)) {
            respond(exchange, 404, "{\"detail\":\"no member profile\"}");
            return;
        }
        long outstanding = FINES_OUTSTANDING.getOrDefault(username, 0L);
        respond(exchange, 200, JSON.writeValueAsString(Map.of(
                "totalOutstanding", outstanding,
                "currency", "INR",
                "delinquencyThreshold", 200,
                "delinquent", outstanding > 200)));
    }

    private static String jwtUsername(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length < 2) {
                return null;
            }
            byte[] payload = Base64.getUrlDecoder().decode(parts[1]);
            JsonNode claims = JSON.readTree(payload);
            return claims.hasNonNull("preferred_username") ? claims.get("preferred_username").asText() : null;
        } catch (RuntimeException error) {
            return null;
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private UUID newBook(int copies) {
        UUID bookId = UUID.randomUUID();
        CATALOG.addBook(bookId, copies);
        return bookId;
    }

    private static String expectedTitle(UUID bookId) {
        String id = bookId.toString();
        return "Stub Book " + id.substring(0, Math.min(8, id.length()));
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + "/api/circulation" + path);
    }

    private HttpResponse<String> send(String method, String path, String body, String token,
                                      Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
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

    private HttpResponse<String> send(String method, String path, String body, String token) throws Exception {
        return send(method, path, body, token, Map.of());
    }

    private JsonNode parse(HttpResponse<String> response) throws Exception {
        return json.readTree(response.body());
    }

    private static String borrowJson(UUID bookId) {
        return "{\"bookId\":\"" + bookId + "\"}";
    }

    @Test
    void borrowHappyPathRunsSagaPersistsLoanAndEmitsAvroEvent() throws Exception {
        UUID bookId = newBook(2);
        String correlationId = "corr-" + UUID.randomUUID();
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        int reserveCallsBefore = CATALOG.reserveCalls();

        HttpResponse<String> response = send("POST", "/loans", borrowJson(bookId),
                CirculationTestTokens.memberToken("member1"),
                Map.of("X-Correlation-ID", correlationId, "traceparent", traceparent));
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(201);
        JsonNode loan = parse(response);
        String loanId = loan.path("id").asText();
        String sagaId = loan.path("sagaId").asText();
        String copyId = loan.path("copyId").asText();
        assertThat(UUID.fromString(loanId)).isNotNull();
        assertThat(UUID.fromString(sagaId)).isNotNull();
        assertThat(loan.path("memberId").asText()).isEqualTo(MEMBER1_ID.toString());
        assertThat(loan.path("memberUsername").asText()).isEqualTo("member1");
        assertThat(loan.path("bookId").asText()).isEqualTo(bookId.toString());
        assertThat(loan.path("bookTitle").asText()).isEqualTo(expectedTitle(bookId));
        assertThat(loan.path("bookAuthor").asText()).isEqualTo("Stub Author");
        assertThat(loan.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(loan.path("returnedAt").isNull()).isTrue();
        assertThat(loan.path("sagaState").asText()).isEqualTo("COMPLETED");

        assertThat(CATALOG.copyIds(bookId)).contains(UUID.fromString(copyId));
        assertThat(CATALOG.availableCount(bookId)).isEqualTo(1);
        assertThat(CATALOG.isCopyAvailable(bookId, UUID.fromString(copyId))).isFalse();
        assertThat(CATALOG.reserveCalls()).isEqualTo(reserveCallsBefore + 1);

        Instant borrowedAt = Instant.parse(loan.path("borrowedAt").asText());
        Instant dueAt = Instant.parse(loan.path("dueAt").asText());
        assertThat(dueAt).isEqualTo(borrowedAt.plus(14, ChronoUnit.DAYS));

        Map<String, Object> loanRow = jdbc.sql("""
                SELECT member_id, member_username, book_id, copy_id, book_title, book_author,
                       borrowed_at, due_at, returned_at, status, saga_id
                FROM loans WHERE id = :id
                """).param("id", UUID.fromString(loanId)).query().singleRow();
        assertThat(loanRow.get("member_id")).isEqualTo(MEMBER1_ID);
        assertThat(loanRow.get("member_username")).isEqualTo("member1");
        assertThat(loanRow.get("book_id")).isEqualTo(bookId);
        assertThat(loanRow.get("copy_id")).isEqualTo(UUID.fromString(copyId));
        assertThat(loanRow.get("book_title")).isEqualTo(expectedTitle(bookId));
        assertThat(loanRow.get("status")).isEqualTo("ACTIVE");
        assertThat(loanRow.get("returned_at")).isNull();
        assertThat(instant(loanRow.get("due_at"))).isEqualTo(dueAt);
        assertThat(loanRow.get("saga_id")).isEqualTo(UUID.fromString(sagaId));

        Map<String, Object> sagaRow = jdbc.sql("""
                SELECT loan_id, member_id, book_id, copy_id, state, failure_reason
                FROM borrow_saga WHERE id = :id
                """).param("id", UUID.fromString(sagaId)).query().singleRow();
        assertThat(sagaRow.get("state")).isEqualTo("COMPLETED");
        assertThat(sagaRow.get("loan_id")).isEqualTo(UUID.fromString(loanId));
        assertThat(sagaRow.get("member_id")).isEqualTo(MEMBER1_ID);
        assertThat(sagaRow.get("copy_id")).isEqualTo(UUID.fromString(copyId));
        assertThat(sagaRow.get("failure_reason")).isNull();

        HttpResponse<String> detail = send("GET", "/loans/" + loanId, null,
                CirculationTestTokens.memberToken("member1"));
        assertThat(detail.statusCode()).isEqualTo(200);
        JsonNode detailJson = parse(detail);
        assertThat(detailJson.path("sagaId").asText()).isEqualTo(sagaId);
        assertThat(detailJson.path("sagaState").asText()).isEqualTo("COMPLETED");

        HttpResponse<String> sagaResponse = send("GET", "/sagas/" + sagaId, null,
                CirculationTestTokens.memberToken("member1"));
        assertThat(sagaResponse.statusCode()).isEqualTo(200);
        JsonNode saga = parse(sagaResponse);
        assertThat(saga.path("state").asText()).isEqualTo("COMPLETED");
        assertThat(saga.path("loanId").asText()).isEqualTo(loanId);
        assertThat(saga.path("memberId").asText()).isEqualTo(MEMBER1_ID.toString());
        assertThat(saga.path("bookId").asText()).isEqualTo(bookId.toString());
        assertThat(saga.path("copyId").asText()).isEqualTo(copyId);
        assertThat(saga.path("failureReason").isNull()).isTrue();
        JsonNode transitions = saga.path("transitions");
        assertThat(transitions).hasSize(5);
        List<String> toStates = new ArrayList<>();
        transitions.forEach(transition -> toStates.add(transition.path("toState").asText()));
        assertThat(toStates).containsExactly(
                "STARTED", "MEMBER_VERIFIED", "COPIES_RESERVED", "LOAN_CREATED", "COMPLETED");
        assertThat(transitions.get(0).path("fromState").isNull()).isTrue();
        for (int index = 1; index < transitions.size(); index++) {
            assertThat(transitions.get(index).path("fromState").asText()).isEqualTo(toStates.get(index - 1));
            assertThat(transitions.get(index).path("occurredAt").asText()).isNotBlank();
        }

        HttpResponse<String> list = send("GET", "/loans", null, CirculationTestTokens.memberToken("member1"));
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(containsLoan(parse(list), loanId)).isTrue();

        Long outboxRows = jdbc.sql("""
                SELECT count(*) FROM outbox
                WHERE event_type = 'loan.borrowed' AND aggregate_id = :id
                """).param("id", UUID.fromString(loanId)).query(Long.class).single();
        assertThat(outboxRows).isEqualTo(1);

        GenericRecord event = awaitEvent(loanId, "loan.borrowed", Duration.ofSeconds(20));
        assertThat(text(event, "actor")).isEqualTo("member1");
        assertThat(text(event, "correlationId")).isEqualTo(correlationId);
        assertThat(text(event, "traceparent")).isEqualTo(traceparent);
        assertThat(((Number) event.get("schemaVersion")).intValue()).isEqualTo(1);
        assertThat(UUID.fromString(text(event, "eventId"))).isNotNull();
        assertThat(Instant.parse(text(event, "occurredAt")))
                .isBetween(Instant.now().minusSeconds(120), Instant.now().plusSeconds(5));
        GenericRecord payload = payload(event);
        assertThat(text(payload, "eventType")).isEqualTo("loan.borrowed");
        assertThat(text(payload, "loanId")).isEqualTo(loanId);
        assertThat(text(payload, "memberId")).isEqualTo(MEMBER1_ID.toString());
        assertThat(text(payload, "bookId")).isEqualTo(bookId.toString());
        assertThat(text(payload, "copyId")).isEqualTo(copyId);
        assertThat(text(payload, "sagaId")).isEqualTo(sagaId);
        assertThat(text(payload, "status")).isEqualTo("ACTIVE");
        assertThat(text(payload, "dueAt")).isEqualTo(loan.path("dueAt").asText());
        assertThat(payload.get("returnedAt")).isNull();
        List<String> payloadFields = payload.getSchema().getFields().stream()
                .map(Schema.Field::name).toList();
        assertThat(payloadFields).doesNotContain("username", "email", "phone", "address");
    }

    @Test
    void borrowFailsCleanlyWithNoCopiesAvailableAndLeavesNoLoan() throws Exception {
        UUID bookId = newBook(0);
        String token = CirculationTestTokens.memberToken("member1");

        HttpResponse<String> response = send("POST", "/loans", borrowJson(bookId), token);

        assertThat(response.statusCode()).isEqualTo(409);
        JsonNode problem = parse(response);
        assertThat(problem.path("detail").asText()).contains("No copies of book " + bookId + " are available");
        assertThat(problem.path("title").asText()).isEqualTo("Conflict");

        assertThat(loanCount(bookId)).isZero();
        Long outboxRows = jdbc.sql("""
                SELECT count(*) FROM outbox WHERE payload LIKE :needle
                """).param("needle", "%" + bookId + "%").query(Long.class).single();
        assertThat(outboxRows).isZero();

        Map<String, Object> sagaRow = jdbc.sql("""
                SELECT id, state, failure_reason FROM borrow_saga WHERE book_id = :bookId
                """).param("bookId", bookId).query().singleRow();
        assertThat(sagaRow.get("state")).isEqualTo("FAILED");
        assertThat(sagaRow.get("failure_reason").toString()).contains("Insufficient available copies");

        HttpResponse<String> sagaResponse = send("GET", "/sagas/" + sagaRow.get("id"), null, token);
        assertThat(sagaResponse.statusCode()).isEqualTo(200);
        JsonNode saga = parse(sagaResponse);
        assertThat(saga.path("state").asText()).isEqualTo("FAILED");
        assertThat(saga.path("failureReason").asText()).contains("Insufficient available copies");
        JsonNode transitions = saga.path("transitions");
        assertThat(transitions).hasSize(3);
        assertThat(transitions.get(0).path("toState").asText()).isEqualTo("STARTED");
        assertThat(transitions.get(1).path("toState").asText()).isEqualTo("MEMBER_VERIFIED");
        assertThat(transitions.get(2).path("fromState").asText()).isEqualTo("MEMBER_VERIFIED");
        assertThat(transitions.get(2).path("toState").asText()).isEqualTo("FAILED");
        assertThat(CATALOG.availableCount(bookId)).isZero();
    }

    @Test
    void borrowIsRefusedForSuspendedDelinquentAndUnlinkedMembersWithoutReserving() throws Exception {
        int reserveBefore = CATALOG.reserveCalls();

        UUID suspendedBook = newBook(1);
        HttpResponse<String> suspended = send("POST", "/loans", borrowJson(suspendedBook),
                CirculationTestTokens.memberToken("member_suspended"));
        assertThat(suspended.statusCode()).isEqualTo(409);
        assertThat(parse(suspended).path("detail").asText()).contains("SUSPENDED");
        assertThat(loanCount(suspendedBook)).isZero();
        assertThat(CATALOG.availableCount(suspendedBook)).isEqualTo(1);
        Map<String, Object> suspendedSaga = jdbc.sql("""
                SELECT id, state, failure_reason FROM borrow_saga WHERE book_id = :bookId
                """).param("bookId", suspendedBook).query().singleRow();
        assertThat(suspendedSaga.get("state")).isEqualTo("FAILED");
        assertThat(suspendedSaga.get("failure_reason").toString()).contains("member status is SUSPENDED");
        JsonNode suspendedHistory = parse(send("GET", "/sagas/" + suspendedSaga.get("id"), null,
                CirculationTestTokens.memberToken("member1")));
        assertThat(suspendedHistory.path("transitions")).hasSize(2);
        assertThat(suspendedHistory.path("transitions").get(0).path("toState").asText()).isEqualTo("STARTED");
        assertThat(suspendedHistory.path("transitions").get(1).path("toState").asText()).isEqualTo("FAILED");

        UUID delinquentBook = newBook(1);
        HttpResponse<String> delinquent = send("POST", "/loans", borrowJson(delinquentBook),
                CirculationTestTokens.memberToken("member_delinquent"));
        assertThat(delinquent.statusCode()).isEqualTo(409);
        assertThat(parse(delinquent).path("detail").asText()).contains("DELINQUENT");
        assertThat(loanCount(delinquentBook)).isZero();
        assertThat(CATALOG.availableCount(delinquentBook)).isEqualTo(1);

        UUID ghostBook = newBook(1);
        HttpResponse<String> ghost = send("POST", "/loans", borrowJson(ghostBook),
                CirculationTestTokens.memberToken("ghost"));
        assertThat(ghost.statusCode()).isEqualTo(404);
        assertThat(parse(ghost).path("detail").asText()).contains("No member profile");
        assertThat(loanCount(ghostBook)).isZero();
        Map<String, Object> ghostSaga = jdbc.sql("""
                SELECT state, failure_reason FROM borrow_saga WHERE book_id = :bookId
                """).param("bookId", ghostBook).query().singleRow();
        assertThat(ghostSaga.get("state")).isEqualTo("FAILED");
        assertThat(ghostSaga.get("failure_reason").toString()).contains("member profile not found");

        UUID unavailableBook = newBook(1);
        MEMBERS_UNAVAILABLE.set(true);
        try {
            HttpResponse<String> membersDown = send("POST", "/loans", borrowJson(unavailableBook),
                    CirculationTestTokens.memberToken("member1"));
            assertThat(membersDown.statusCode()).isEqualTo(503);
            assertThat(parse(membersDown).path("detail").asText()).contains("Members service is unavailable");
            assertThat(loanCount(unavailableBook)).isZero();
        } finally {
            MEMBERS_UNAVAILABLE.set(false);
        }

        assertThat(CATALOG.reserveCalls()).isEqualTo(reserveBefore);
    }

    @Test
    void borrowBlockedByUnpaidFinesCompensatesByReleasingCopyAndLeavesNoLoan() throws Exception {
        FINES_OUTSTANDING.put("member_fine", 25L);
        try {
            UUID bookId = newBook(1);
            String token = CirculationTestTokens.memberToken("member_fine");
            int reserveBefore = CATALOG.reserveCalls();
            int releaseBefore = CATALOG.releaseCalls();

            HttpResponse<String> response = send("POST", "/loans", borrowJson(bookId), token);

            assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(409);
            JsonNode problem = parse(response);
            assertThat(problem.path("detail").asText())
                    .isEqualTo("Borrowing blocked: unpaid fines of ₹25");
            assertThat(loanCount(bookId)).isZero();
            assertThat(CATALOG.reserveCalls()).isEqualTo(reserveBefore + 1);
            assertThat(CATALOG.releaseCalls()).isEqualTo(releaseBefore + 1);
            assertThat(CATALOG.availableCount(bookId)).isEqualTo(1);

            Map<String, Object> sagaRow = jdbc.sql("""
                    SELECT id, loan_id, copy_id, state, failure_reason
                    FROM borrow_saga WHERE book_id = :bookId
                    """).param("bookId", bookId).query().singleRow();
            assertThat(sagaRow.get("state")).isEqualTo("COMPENSATED");
            assertThat(sagaRow.get("loan_id")).isNull();
            assertThat(sagaRow.get("copy_id")).isNotNull();
            assertThat(sagaRow.get("failure_reason").toString()).contains("unpaid fines of ₹25");

            JsonNode saga = parse(send("GET", "/sagas/" + sagaRow.get("id"), null, token));
            assertThat(saga.path("state").asText()).isEqualTo("COMPENSATED");
            assertThat(saga.path("failureReason").asText()).contains("unpaid fines of ₹25");
            assertThat(saga.path("loanId").isNull()).isTrue();
            assertThat(saga.path("copyId").asText()).isEqualTo(sagaRow.get("copy_id").toString());
            List<String> toStates = new ArrayList<>();
            saga.path("transitions").forEach(transition -> toStates.add(transition.path("toState").asText()));
            assertThat(toStates).containsExactly(
                    "STARTED", "MEMBER_VERIFIED", "COPIES_RESERVED", "COMPENSATING", "COMPENSATED");

            Long outboxRows = jdbc.sql("""
                    SELECT count(*) FROM outbox WHERE payload LIKE :needle
                    """).param("needle", "%" + bookId + "%").query(Long.class).single();
            assertThat(outboxRows).isZero();
        } finally {
            FINES_OUTSTANDING.remove("member_fine");
        }
    }

    @Test
    void borrowFailsClosedAndCompensatesWhenFinesServiceIsUnavailable() throws Exception {
        UUID bookId = newBook(1);
        String token = CirculationTestTokens.memberToken("member1");
        int reserveBefore = CATALOG.reserveCalls();
        int releaseBefore = CATALOG.releaseCalls();
        FINES_UNAVAILABLE.set(true);
        try {
            HttpResponse<String> response = send("POST", "/loans", borrowJson(bookId), token);

            assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(503);
            assertThat(parse(response).path("detail").asText()).contains("Fines service is unavailable");
            assertThat(loanCount(bookId)).isZero();
            assertThat(CATALOG.reserveCalls()).isEqualTo(reserveBefore + 1);
            assertThat(CATALOG.releaseCalls()).isEqualTo(releaseBefore + 1);
            assertThat(CATALOG.availableCount(bookId)).isEqualTo(1);

            Map<String, Object> sagaRow = jdbc.sql("""
                    SELECT id, state, failure_reason FROM borrow_saga WHERE book_id = :bookId
                    """).param("bookId", bookId).query().singleRow();
            assertThat(sagaRow.get("state")).isEqualTo("COMPENSATED");
            assertThat(sagaRow.get("failure_reason").toString()).contains("fines service unavailable");
            JsonNode saga = parse(send("GET", "/sagas/" + sagaRow.get("id"), null, token));
            List<String> toStates = new ArrayList<>();
            saga.path("transitions").forEach(transition -> toStates.add(transition.path("toState").asText()));
            assertThat(toStates).containsExactly(
                    "STARTED", "MEMBER_VERIFIED", "COPIES_RESERVED", "COMPENSATING", "COMPENSATED");
        } finally {
            FINES_UNAVAILABLE.set(false);
        }
    }

    @Test
    void borrowBlockedByMaxActiveLoansWithoutReserving() throws Exception {
        String token = CirculationTestTokens.memberToken("member_limit");
        Instant now = Instant.now().minus(2, ChronoUnit.DAYS);
        for (int index = 0; index < 5; index++) {
            jdbc.sql("""
                    INSERT INTO loans (id, member_id, member_username, book_id, copy_id, book_title,
                                       book_author, borrowed_at, due_at, returned_at, status, saga_id)
                    VALUES (:id, :memberId, :username, :bookId, :copyId, 'Seed', 'Seed',
                            :borrowedAt, :dueAt, NULL, 'ACTIVE', :sagaId)
                    """)
                    .param("id", UUID.randomUUID())
                    .param("memberId", LIMIT_MEMBER_ID)
                    .param("username", "member_limit")
                    .param("bookId", UUID.randomUUID())
                    .param("copyId", UUID.randomUUID())
                    .param("borrowedAt", OffsetDateTime.ofInstant(now, java.time.ZoneOffset.UTC))
                    .param("dueAt", OffsetDateTime.ofInstant(now.plus(14, ChronoUnit.DAYS),
                            java.time.ZoneOffset.UTC))
                    .param("sagaId", UUID.randomUUID())
                    .update();
        }
        UUID bookId = newBook(1);
        int reserveBefore = CATALOG.reserveCalls();

        HttpResponse<String> response = send("POST", "/loans", borrowJson(bookId), token);

        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(409);
        assertThat(parse(response).path("detail").asText())
                .isEqualTo("Borrowing blocked: maximum of 5 active loans reached");
        assertThat(loanCount(bookId)).isZero();
        assertThat(CATALOG.reserveCalls()).isEqualTo(reserveBefore);
        assertThat(CATALOG.availableCount(bookId)).isEqualTo(1);
        Map<String, Object> sagaRow = jdbc.sql("""
                SELECT id, state, failure_reason FROM borrow_saga WHERE book_id = :bookId
                """).param("bookId", bookId).query().singleRow();
        assertThat(sagaRow.get("state")).isEqualTo("FAILED");
        assertThat(sagaRow.get("failure_reason").toString()).contains("maximum of 5 active loans");
        JsonNode saga = parse(send("GET", "/sagas/" + sagaRow.get("id"), null, token));
        List<String> toStates = new ArrayList<>();
        saga.path("transitions").forEach(transition -> toStates.add(transition.path("toState").asText()));
        assertThat(toStates).containsExactly("STARTED", "MEMBER_VERIFIED", "FAILED");
    }

    @Test
    void borrowMapsCatalogFailuresValidationAndUnavailableService() throws Exception {
        String token = CirculationTestTokens.memberToken("member1");

        UUID unknownBook = UUID.randomUUID();
        HttpResponse<String> notFound = send("POST", "/loans", borrowJson(unknownBook), token);
        assertThat(notFound.statusCode()).as("body=%s", notFound.body()).isEqualTo(404);
        assertThat(parse(notFound).path("detail").asText()).contains("Book " + unknownBook + " not found");
        assertThat(loanCount(unknownBook)).isZero();
        Map<String, Object> notFoundSaga = jdbc.sql("""
                SELECT id, state, failure_reason FROM borrow_saga WHERE book_id = :bookId
                """).param("bookId", unknownBook).query().singleRow();
        assertThat(notFoundSaga.get("state")).isEqualTo("FAILED");
        assertThat(notFoundSaga.get("failure_reason").toString()).contains("not found");
        assertThat(parse(send("GET", "/sagas/" + notFoundSaga.get("id"), null, token))
                .path("transitions")).hasSize(3);

        UUID downBook = newBook(1);
        CATALOG.setUnavailable(true);
        try {
            HttpResponse<String> unavailable = send("POST", "/loans", borrowJson(downBook), token);
            assertThat(unavailable.statusCode()).isEqualTo(503);
            assertThat(parse(unavailable).path("detail").asText())
                    .contains("Catalog inventory service is unavailable");
            assertThat(loanCount(downBook)).isZero();
            assertThat(CATALOG.availableCount(downBook)).isEqualTo(1);
            Map<String, Object> downSaga = jdbc.sql("""
                    SELECT state, failure_reason FROM borrow_saga WHERE book_id = :bookId
                    """).param("bookId", downBook).query().singleRow();
            assertThat(downSaga.get("state")).isEqualTo("FAILED");
            assertThat(downSaga.get("failure_reason").toString()).contains("reserve failed");
        } finally {
            CATALOG.setUnavailable(false);
        }

        HttpResponse<String> missingBookId = send("POST", "/loans", "{}", token);
        assertThat(missingBookId.statusCode()).isEqualTo(400);
        assertThat(parse(missingBookId).path("errors").has("bookId")).isTrue();

        HttpResponse<String> malformed = send("POST", "/loans", "{\"bookId\":\"not-a-uuid\"}", token);
        assertThat(malformed.statusCode()).isEqualTo(400);
        assertThat(parse(malformed).path("detail").asText()).contains("Malformed request body");

        assertThat(send("GET", "/loans/not-a-uuid", null, token).statusCode()).isEqualTo(400);
        assertThat(send("GET", "/loans/" + UUID.randomUUID(), null, token).statusCode()).isEqualTo(404);
        assertThat(send("GET", "/sagas/" + UUID.randomUUID(), null, token).statusCode()).isEqualTo(404);
    }

    @Test
    void returnClosesLoanReleasesCopyAndEmitsReturnedEvent() throws Exception {
        UUID bookId = newBook(1);
        String memberToken = CirculationTestTokens.memberToken("member1");
        JsonNode borrowed = parse(send("POST", "/loans", borrowJson(bookId), memberToken));
        String loanId = borrowed.path("id").asText();
        String copyId = borrowed.path("copyId").asText();
        String sagaId = borrowed.path("sagaId").asText();
        assertThat(CATALOG.isCopyAvailable(bookId, UUID.fromString(copyId))).isFalse();
        int releaseCallsBefore = CATALOG.releaseCalls();

        HttpResponse<String> response = send("POST", "/loans/" + loanId + "/return", null, memberToken);

        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);
        JsonNode returned = parse(response);
        assertThat(returned.path("status").asText()).isEqualTo("RETURNED");
        assertThat(returned.path("returnedAt").isNull()).isFalse();
        assertThat(returned.path("dueAt").asText()).isEqualTo(borrowed.path("dueAt").asText());
        assertThat(returned.path("sagaId").asText()).isEqualTo(sagaId);
        assertThat(returned.path("sagaState").asText()).isEqualTo("COMPLETED");

        assertThat(CATALOG.releaseCalls()).isEqualTo(releaseCallsBefore + 1);
        assertThat(CATALOG.isCopyAvailable(bookId, UUID.fromString(copyId))).isTrue();

        Map<String, Object> row = jdbc.sql("SELECT status, returned_at FROM loans WHERE id = :id")
                .param("id", UUID.fromString(loanId)).query().singleRow();
        assertThat(row.get("status")).isEqualTo("RETURNED");
        assertThat(instant(row.get("returned_at")))
                .isEqualTo(Instant.parse(returned.path("returnedAt").asText()));

        Long outboxRows = jdbc.sql("""
                SELECT count(*) FROM outbox
                WHERE event_type = 'loan.returned' AND aggregate_id = :id
                """).param("id", UUID.fromString(loanId)).query(Long.class).single();
        assertThat(outboxRows).isEqualTo(1);
        GenericRecord event = awaitEvent(loanId, "loan.returned", Duration.ofSeconds(10));
        assertThat(text(event, "actor")).isEqualTo("member1");
        GenericRecord payload = payload(event);
        assertThat(text(payload, "eventType")).isEqualTo("loan.returned");
        assertThat(text(payload, "loanId")).isEqualTo(loanId);
        assertThat(text(payload, "status")).isEqualTo("RETURNED");
        assertThat(text(payload, "returnedAt")).isEqualTo(returned.path("returnedAt").asText());
        assertThat(text(payload, "dueAt")).isEqualTo(returned.path("dueAt").asText());

        HttpResponse<String> again = send("POST", "/loans/" + loanId + "/return", null, memberToken);
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(parse(again).path("detail").asText()).contains("already returned");
        assertThat(CATALOG.releaseCalls()).isEqualTo(releaseCallsBefore + 1);
        assertThat(CATALOG.isCopyAvailable(bookId, UUID.fromString(copyId))).isTrue();

        JsonNode detail = parse(send("GET", "/loans/" + loanId, null, memberToken));
        assertThat(detail.path("status").asText()).isEqualTo("RETURNED");
        JsonNode listed = parse(send("GET", "/loans", null, memberToken));
        assertThat(containsLoan(listed, loanId)).isTrue();
    }

    @Test
    void ownershipAndRoleRulesHoldForLoansAndSagas() throws Exception {
        String member1Token = CirculationTestTokens.memberToken("member1");
        String member2Token = CirculationTestTokens.memberToken("member2");
        String librarianToken = CirculationTestTokens.librarianToken();
        String adminToken = CirculationTestTokens.adminToken();

        UUID book1 = newBook(1);
        UUID book2 = newBook(1);
        JsonNode loan1 = parse(send("POST", "/loans", borrowJson(book1), member1Token));
        JsonNode loan2 = parse(send("POST", "/loans", borrowJson(book2), member2Token));
        String loan1Id = loan1.path("id").asText();
        String loan2Id = loan2.path("id").asText();
        String copy2Id = loan2.path("copyId").asText();

        assertThat(send("GET", "/loans", null, null).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/loans", borrowJson(newBook(1)), null).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/loans/" + loan1Id + "/return", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/sagas/" + loan1.path("sagaId").asText(), null, null).statusCode())
                .isEqualTo(401);
        assertThat(send("GET", "/loans", null, "not-a-jwt").statusCode()).isEqualTo(401);
        assertThat(send("GET", "/loans", null,
                CirculationTestTokens.untrustedToken("member1", List.of("member"))).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/loans", null,
                CirculationTestTokens.expiredToken("member1", List.of("member"))).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/loans", null, CirculationTestTokens.tokenWithoutRealmAccess()).statusCode())
                .isEqualTo(403);
        assertThat(send("POST", "/loans", borrowJson(newBook(1)),
                CirculationTestTokens.tokenWithoutRealmAccess()).statusCode()).isEqualTo(403);

        JsonNode member1Loans = parse(send("GET", "/loans", null, member1Token));
        assertThat(containsLoan(member1Loans, loan1Id)).isTrue();
        assertThat(containsLoan(member1Loans, loan2Id)).isFalse();
        JsonNode member2Loans = parse(send("GET", "/loans", null, member2Token));
        assertThat(containsLoan(member2Loans, loan2Id)).isTrue();
        assertThat(containsLoan(member2Loans, loan1Id)).isFalse();

        assertThat(send("GET", "/loans/" + loan2Id, null, member1Token).statusCode()).isEqualTo(403);
        assertThat(send("POST", "/loans/" + loan2Id + "/return", null, member1Token).statusCode())
                .isEqualTo(403);
        assertThat(CATALOG.isCopyAvailable(book2, UUID.fromString(copy2Id))).isFalse();

        JsonNode librarianLoans = parse(send("GET", "/loans", null, librarianToken));
        assertThat(containsLoan(librarianLoans, loan1Id)).isTrue();
        assertThat(containsLoan(librarianLoans, loan2Id)).isTrue();
        assertThat(send("GET", "/loans/" + loan2Id, null, adminToken).statusCode()).isEqualTo(200);

        HttpResponse<String> staffReturn = send("POST", "/loans/" + loan2Id + "/return", null, librarianToken);
        assertThat(staffReturn.statusCode()).isEqualTo(200);
        assertThat(parse(staffReturn).path("status").asText()).isEqualTo("RETURNED");
        assertThat(CATALOG.isCopyAvailable(book2, UUID.fromString(copy2Id))).isTrue();
        GenericRecord event = awaitEvent(loan2Id, "loan.returned", Duration.ofSeconds(10));
        assertThat(text(event, "actor")).isEqualTo("librarian1");

        JsonNode member2After = parse(send("GET", "/loans/" + loan2Id, null, member2Token));
        assertThat(member2After.path("status").asText()).isEqualTo("RETURNED");
    }

    @Test
    void openApiDocumentationIsPublishedAs31() throws Exception {
        HttpResponse<String> response = send("GET", "/v3/api-docs", null, null);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode doc = parse(response);
        assertThat(doc.path("openapi").asText()).startsWith("3.1");
        assertThat(doc.path("paths").has("/loans")).isTrue();
        assertThat(doc.path("paths").has("/loans/{id}")).isTrue();
        assertThat(doc.path("paths").has("/loans/{id}/return")).isTrue();
        assertThat(doc.path("paths").has("/sagas/{id}")).isTrue();
        assertThat(doc.path("info").path("description").asText())
                .contains("14-day", "STARTED", "COMPLETED", "FAILED", "ACTIVE", "RETURNED",
                        "unpaid fines", "COMPENSATING", "COMPENSATED");
    }

    @Test
    void schemaRegistryEnforcesBackwardCompatibilityAndVerifierDecodesEvents() throws Exception {
        UUID bookId = newBook(1);
        JsonNode borrowed = parse(send("POST", "/loans", borrowJson(bookId),
                CirculationTestTokens.memberToken("member1")));
        String loanId = borrowed.path("id").asText();
        awaitEvent(loanId, "loan.borrowed", Duration.ofSeconds(20));

        awaitSchemaRegistry();
        SchemaRegistryClient client = new SchemaRegistryClient(schemaRegistryUrl, json);
        int registeredId = client.register("circulation.events-value", eventSchema.schemaJson());
        assertThat(registeredId).isPositive();
        assertThat(client.compatibility("circulation.events-value")).isEqualTo("BACKWARD");
        assertThat(client.isCompatible("circulation.events-value", eventSchema.schemaJson())).isTrue();
        assertThat(client.fetchSchema(registeredId).toString()).isEqualTo(eventSchema.schema().toString());

        ObjectNode schemaNode = (ObjectNode) json.readTree(eventSchema.schemaJson());
        ArrayNode fields = (ArrayNode) schemaNode.get("fields");
        fields.add(json.createObjectNode().put("name", "breakingRequiredField").put("type", "string"));
        String incompatible = json.writeValueAsString(schemaNode);
        assertThat(client.isCompatible("circulation.events-value", incompatible)).isFalse();
        SchemaRegistryClient rejecting = new SchemaRegistryClient(schemaRegistryUrl, json);
        assertThatThrownBy(() -> rejecting.register("circulation.events-value", incompatible))
                .isInstanceOf(EventBackendException.class)
                .hasMessageContaining("rejected");

        int printed = CirculationEventVerifier.run(new String[]{
                "--bootstrap", bootstrapServers(),
                "--schema-registry", schemaRegistryUrl,
                "--topic", "circulation.events",
                "--count", "1",
                "--timeout-ms", "20000"
        });
        assertThat(printed).isEqualTo(1);
    }

    private long loanCount(UUID bookId) {
        return jdbc.sql("SELECT count(*) FROM loans WHERE book_id = :bookId")
                .param("bookId", bookId)
                .query(Long.class)
                .single();
    }

    private static Instant instant(Object value) {
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime.toInstant();
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        throw new AssertionError("Unexpected time column value: " + value);
    }

    private static boolean containsLoan(JsonNode loans, String loanId) {
        for (JsonNode loan : loans) {
            if (loanId.equals(loan.path("id").asText())) {
                return true;
            }
        }
        return false;
    }

    private GenericRecord awaitEvent(String loanId, String eventType, Duration timeout) throws Exception {
        return awaitEvent(record -> {
            GenericRecord payload = payload(record);
            return loanId.equals(text(payload, "loanId"))
                    && eventType.equals(text(payload, "eventType"));
        }, timeout);
    }

    private GenericRecord awaitEvent(Predicate<GenericRecord> matcher, Duration timeout) throws Exception {
        List<GenericRecord> found = collectEvents(matcher, 1, timeout);
        if (found.isEmpty()) {
            throw new AssertionError("Expected circulation event was not observed within " + timeout);
        }
        return found.get(0);
    }

    private List<GenericRecord> collectEvents(Predicate<GenericRecord> matcher, int expected,
                                              Duration timeout) throws Exception {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers());
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "circulation-test-" + UUID.randomUUID());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        SchemaRegistryClient reader = new SchemaRegistryClient(schemaRegistryUrl, json);
        List<GenericRecord> found = new ArrayList<>();
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(properties)) {
            List<TopicPartition> partitions = consumer.partitionsFor("circulation.events").stream()
                    .map(info -> new TopicPartition(info.topic(), info.partition()))
                    .toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            while (System.currentTimeMillis() < deadline && found.size() < expected) {
                ConsumerRecords<String, byte[]> records = consumer.poll(Duration.ofMillis(200));
                for (ConsumerRecord<String, byte[]> record : records) {
                    GenericRecord decoded = eventSchema.decode(record.value(), reader::fetchSchema).record();
                    if (matcher.test(decoded)) {
                        found.add(decoded);
                        if (found.size() >= expected) {
                            break;
                        }
                    }
                }
            }
        }
        return found;
    }

    private void awaitSchemaRegistry() throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpResponse<String> response = http.send(
                        HttpRequest.newBuilder(URI.create(schemaRegistryUrl + "/subjects")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    return;
                }
            } catch (Exception ignored) {
                // Schema registry process is still starting inside Redpanda.
            }
            Thread.sleep(250);
        }
        throw new AssertionError("Schema registry not ready at " + schemaRegistryUrl);
    }

    private static GenericRecord payload(GenericRecord event) {
        return (GenericRecord) event.get("payload");
    }

    private static String text(GenericRecord record, String field) {
        Object value = record.get(field);
        return value == null ? null : value.toString();
    }

    private record StubMember(UUID id, String username, String status) {
    }
}
