package com.microdemo.circulation;

import com.microdemo.circulation.audit.AuditAnchor;
import com.microdemo.circulation.audit.AuditAnchorService;
import com.microdemo.circulation.audit.AuditRecord;
import com.microdemo.circulation.events.CirculationEventSchema;
import com.microdemo.circulation.events.EventBackendException;
import com.microdemo.circulation.events.SchemaRegistryClient;
import com.microdemo.circulation.tools.CirculationEventVerifier;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.EncoderFactory;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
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
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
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
import java.time.LocalDate;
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
    private static final UUID HOLD_MEMBER1_ID = UUID.fromString("12121212-aaaa-4aaa-8aaa-121212121212");
    private static final UUID HOLD_MEMBER2_ID = UUID.fromString("23232323-bbbb-4bbb-8bbb-232323232323");
    private static final String HOLD_MEMBER1 = "hold_member1";
    private static final String HOLD_MEMBER2 = "hold_member2";
    private static final String MINIO_USER = "minio-test";
    private static final String MINIO_PASSWORD = "minio-test-secret";

    private static final Map<String, StubMember> MEMBERS = Map.of(
            "member1", new StubMember(MEMBER1_ID, "member1", "ACTIVE"),
            "member2", new StubMember(MEMBER2_ID, "member2", "ACTIVE"),
            "member_suspended", new StubMember(SUSPENDED_ID, "member_suspended", "SUSPENDED"),
            "member_delinquent", new StubMember(DELINQUENT_ID, "member_delinquent", "DELINQUENT"),
            "member_fine", new StubMember(FINE_MEMBER_ID, "member_fine", "ACTIVE"),
            "member_limit", new StubMember(LIMIT_MEMBER_ID, "member_limit", "ACTIVE"),
            HOLD_MEMBER1, new StubMember(HOLD_MEMBER1_ID, HOLD_MEMBER1, "ACTIVE"),
            HOLD_MEMBER2, new StubMember(HOLD_MEMBER2_ID, HOLD_MEMBER2, "ACTIVE"));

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

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(
            DockerImageName.parse("docker.io/library/redis:7.4-alpine"))
            .withExposedPorts(6379)
            .waitingFor(Wait.forLogMessage(".*Ready to accept connections.*", 1));

    @Container
    static final GenericContainer<?> MINIO = new GenericContainer<>(
            DockerImageName.parse("docker.io/bitnamilegacy/minio:2025.4.22"))
            .withExposedPorts(9000)
            .withEnv("MINIO_ROOT_USER", MINIO_USER)
            .withEnv("MINIO_ROOT_PASSWORD", MINIO_PASSWORD)
            .withEnv("MINIO_DEFAULT_BUCKETS", "audit-anchors")
            .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000)
                    .withStartupTimeout(Duration.ofSeconds(120)));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("circulation.holds.lock-wait-ms", () -> "300");
        registry.add("circulation.holds.expiry-poll-interval-ms", () -> "3600000");
        registry.add("circulation.audit.poll-interval-ms", () -> "100");
        registry.add("circulation.audit.anchor.interval-ms", () -> "3600000");
        registry.add("circulation.audit.anchor.endpoint",
                () -> "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000));
        registry.add("circulation.audit.anchor.access-key", () -> MINIO_USER);
        registry.add("circulation.audit.anchor.secret-key", () -> MINIO_PASSWORD);
        registry.add("circulation.audit.anchor.bucket", () -> "audit-anchors");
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

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    AuditAnchorService auditAnchorService;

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
                UUID id;
                try {
                    id = UUID.fromString(bookId);
                } catch (IllegalArgumentException error) {
                    respond(exchange, 404, "{\"detail\":\"book not found\"}");
                    return;
                }
                if (!CATALOG.hasBook(id)) {
                    respond(exchange, 404, "{\"detail\":\"book not found\"}");
                    return;
                }
                String title = "Stub Book " + bookId.substring(0, Math.min(8, bookId.length()));
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("id", bookId);
                body.put("title", title);
                body.put("author", "Stub Author");
                body.put("totalCopies", CATALOG.copyIds(id).size());
                body.put("availableCopies", CATALOG.availableCount(id));
                respond(exchange, 200, JSON.writeValueAsString(body));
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
    void placeHoldAppendsToFifoQueueAndRejectsIneligibleRequests() throws Exception {
        resetHoldState();
        String hold1Token = CirculationTestTokens.memberToken(HOLD_MEMBER1);
        String hold2Token = CirculationTestTokens.memberToken(HOLD_MEMBER2);
        String librarianToken = CirculationTestTokens.librarianToken();

        UUID fullBook = newBook(1);
        JsonNode borrowed = parse(send("POST", "/loans", borrowJson(fullBook), hold1Token));
        assertThat(CATALOG.availableCount(fullBook)).isZero();

        HttpResponse<String> first = send("POST", "/holds", borrowJson(fullBook), hold2Token);
        assertThat(first.statusCode()).as("body=%s", first.body()).isEqualTo(201);
        JsonNode firstHold = parse(first);
        assertThat(firstHold.path("status").asText()).isEqualTo("WAITING");
        assertThat(firstHold.path("position").asInt()).isEqualTo(1);
        assertThat(firstHold.path("memberId").asText()).isEqualTo(HOLD_MEMBER2_ID.toString());
        assertThat(firstHold.path("bookId").asText()).isEqualTo(fullBook.toString());
        assertThat(firstHold.path("bookTitle").asText()).isEqualTo(expectedTitle(fullBook));
        assertThat(firstHold.path("memberUsername").asText()).isEqualTo(HOLD_MEMBER2);
        String firstHoldId = firstHold.path("id").asText();

        HttpResponse<String> second = send("POST", "/holds", borrowJson(fullBook), hold1Token);
        assertThat(second.statusCode()).as("body=%s", second.body()).isEqualTo(201);
        JsonNode secondHold = parse(second);
        assertThat(secondHold.path("position").asInt()).isEqualTo(2);
        String secondHoldId = secondHold.path("id").asText();

        HttpResponse<String> duplicate = send("POST", "/holds", borrowJson(fullBook), hold1Token);
        assertThat(duplicate.statusCode()).isEqualTo(409);
        assertThat(parse(duplicate).path("detail").asText()).contains("already have an active hold");

        JsonNode mine = parse(send("GET", "/holds", null, hold2Token));
        assertThat(mine).hasSize(1);
        assertThat(mine.get(0).path("id").asText()).isEqualTo(firstHoldId);
        assertThat(mine.get(0).path("position").asInt()).isEqualTo(1);
        JsonNode all = parse(send("GET", "/holds", null, librarianToken));
        assertThat(all.size()).isGreaterThanOrEqualTo(2);

        assertThat(send("GET", "/holds/" + firstHoldId, null, hold1Token).statusCode()).isEqualTo(403);
        assertThat(send("GET", "/holds/" + firstHoldId, null, librarianToken).statusCode()).isEqualTo(200);
        assertThat(send("GET", "/holds/" + UUID.randomUUID(), null, hold1Token).statusCode()).isEqualTo(404);

        assertThat(send("POST", "/holds", borrowJson(fullBook), null).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/holds", borrowJson(fullBook),
                CirculationTestTokens.tokenWithoutRealmAccess()).statusCode()).isEqualTo(403);
        assertThat(send("POST", "/holds", "{}", hold2Token).statusCode()).isEqualTo(400);
        assertThat(send("POST", "/holds", borrowJson(UUID.randomUUID()), hold2Token).statusCode())
                .isEqualTo(404);
        assertThat(send("POST", "/holds", borrowJson(newBook(1)), hold2Token).statusCode()).isEqualTo(409);

        UUID fullBookTwo = newBook(1);
        send("POST", "/loans", borrowJson(fullBookTwo), hold1Token);
        HttpResponse<String> suspended = send("POST", "/holds", borrowJson(fullBookTwo),
                CirculationTestTokens.memberToken("member_suspended"));
        assertThat(suspended.statusCode()).isEqualTo(409);
        assertThat(parse(suspended).path("detail").asText()).contains("SUSPENDED");
        assertThat(send("POST", "/holds", borrowJson(fullBookTwo),
                CirculationTestTokens.memberToken("ghost")).statusCode()).isEqualTo(404);

        Map<String, Object> row = jdbc.sql("""
                SELECT status, queue_seq, member_id, book_id FROM holds WHERE id = :id
                """).param("id", UUID.fromString(secondHoldId)).query().singleRow();
        assertThat(row.get("status")).isEqualTo("WAITING");
        assertThat(row.get("member_id")).isEqualTo(HOLD_MEMBER1_ID);
        assertThat(((Number) row.get("queue_seq")).longValue())
                .isGreaterThan(jdbc.sql("SELECT queue_seq FROM holds WHERE id = :id")
                        .param("id", UUID.fromString(firstHoldId)).query(Long.class).single());
    }

    @Test
    void holdPlacementLockContentionFailsCleanlyAndSucceedsAfterRelease() throws Exception {
        resetHoldState();
        String hold1Token = CirculationTestTokens.memberToken(HOLD_MEMBER1);
        String hold2Token = CirculationTestTokens.memberToken(HOLD_MEMBER2);
        UUID fullBook = newBook(1);
        send("POST", "/loans", borrowJson(fullBook), hold1Token);

        String lockKey = "circulation:holds:lock:" + fullBook;
        redis.opsForValue().set(lockKey, "someone-else", Duration.ofSeconds(10));
        try {
            HttpResponse<String> blocked = send("POST", "/holds", borrowJson(fullBook), hold2Token);
            assertThat(blocked.statusCode()).as("body=%s", blocked.body()).isEqualTo(503);
            assertThat(parse(blocked).path("detail").asText()).contains("Hold queue");
            assertThat(jdbc.sql("SELECT count(*) FROM holds WHERE book_id = :bookId")
                    .param("bookId", fullBook).query(Long.class).single()).isZero();
        } finally {
            redis.delete(lockKey);
        }

        HttpResponse<String> retry = send("POST", "/holds", borrowJson(fullBook), hold2Token);
        assertThat(retry.statusCode()).as("body=%s", retry.body()).isEqualTo(201);
        assertThat(parse(retry).path("position").asInt()).isEqualTo(1);
        assertThat(redis.hasKey(lockKey)).isFalse();
    }

    @Test
    void concurrentHoldPlacementIsSerializedAndPreservesFifoPositions() throws Exception {
        resetHoldState();
        String hold1Token = CirculationTestTokens.memberToken(HOLD_MEMBER1);
        String hold2Token = CirculationTestTokens.memberToken(HOLD_MEMBER2);
        UUID fullBook = newBook(1);
        send("POST", "/loans", borrowJson(fullBook), hold1Token);
        java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(2);
        List<java.util.concurrent.CompletableFuture<HttpResponse<String>>> calls = List.of(
                java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        barrier.await();
                        return send("POST", "/holds", borrowJson(fullBook), hold1Token);
                    } catch (Exception error) {
                        throw new RuntimeException(error);
                    }
                }),
                java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        barrier.await();
                        return send("POST", "/holds", borrowJson(fullBook), hold2Token);
                    } catch (Exception error) {
                        throw new RuntimeException(error);
                    }
                }));
        List<Integer> positions = new ArrayList<>();
        for (var call : calls) {
            HttpResponse<String> response = call.get();
            assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(201);
            positions.add(parse(response).path("position").asInt());
        }
        assertThat(positions).containsExactlyInAnyOrder(1, 2);
        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT member_username, queue_seq FROM holds WHERE book_id = :bookId ORDER BY queue_seq
                """).param("bookId", fullBook).query().listOfRows();
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("member_username")).isIn(HOLD_MEMBER1, HOLD_MEMBER2);
        assertThat(((Number) rows.get(1).get("queue_seq")).longValue())
                .isGreaterThan(((Number) rows.get(0).get("queue_seq")).longValue());
    }

    @Test
    void returnPromotesNextHoldReservesCopyEmitsEventAndCollectConvertsToLoan() throws Exception {
        resetHoldState();
        String hold1Token = CirculationTestTokens.memberToken(HOLD_MEMBER1);
        String hold2Token = CirculationTestTokens.memberToken(HOLD_MEMBER2);
        UUID bookId = newBook(1);
        JsonNode borrowed = parse(send("POST", "/loans", borrowJson(bookId), hold1Token));
        String loanId = borrowed.path("id").asText();
        String returnedCopyId = borrowed.path("copyId").asText();

        JsonNode member2Hold = parse(send("POST", "/holds", borrowJson(bookId), hold2Token));
        String member2HoldId = member2Hold.path("id").asText();
        JsonNode member1Hold = parse(send("POST", "/holds", borrowJson(bookId), hold1Token));
        String member1HoldId = member1Hold.path("id").asText();

        int reserveBefore = CATALOG.reserveCalls();
        HttpResponse<String> returned = send("POST", "/loans/" + loanId + "/return", null, hold1Token);
        assertThat(returned.statusCode()).as("body=%s", returned.body()).isEqualTo(200);
        assertThat(CATALOG.availableCount(bookId)).isZero();
        assertThat(CATALOG.reserveCalls()).isEqualTo(reserveBefore + 1);
        assertThat(CATALOG.isCopyAvailable(bookId, UUID.fromString(returnedCopyId))).isFalse();

        Instant returnedAt = Instant.parse(parse(returned).path("returnedAt").asText());
        JsonNode ready = parse(send("GET", "/holds/" + member2HoldId, null, hold2Token));
        assertThat(ready.path("status").asText()).isEqualTo("READY");
        assertThat(ready.path("position").isNull()).isTrue();
        assertThat(ready.path("copyId").asText()).isEqualTo(returnedCopyId);
        Instant readyAt = Instant.parse(ready.path("readyAt").asText());
        Instant expiresAt = Instant.parse(ready.path("expiresAt").asText());
        assertThat(readyAt).isAfterOrEqualTo(returnedAt);
        assertThat(readyAt).isBefore(returnedAt.plusSeconds(2));
        assertThat(expiresAt).isEqualTo(readyAt.plus(3, ChronoUnit.DAYS));
        GenericRecord readyEvent = awaitHoldEvent(member2HoldId, "hold.ready", Duration.ofSeconds(20));
        assertThat(text(payload(readyEvent), "holdId")).isEqualTo(member2HoldId);
        assertThat(text(payload(readyEvent), "expiresAt")).isEqualTo(expiresAt.toString());
        assertThat(text(payload(readyEvent), "memberId")).isEqualTo(HOLD_MEMBER2_ID.toString());

        JsonNode waiting = parse(send("GET", "/holds/" + member1HoldId, null, hold1Token));
        assertThat(waiting.path("status").asText()).isEqualTo("WAITING");
        assertThat(waiting.path("position").asInt()).isEqualTo(1);

        assertThat(send("POST", "/holds/" + member1HoldId + "/collect", null, hold1Token).statusCode())
                .isEqualTo(409);
        assertThat(send("POST", "/holds/" + member2HoldId + "/collect", null, hold1Token).statusCode())
                .isEqualTo(403);
        assertThat(send("POST", "/holds/" + member2HoldId + "/collect", null, null).statusCode())
                .isEqualTo(401);

        HttpResponse<String> collected = send("POST", "/holds/" + member2HoldId + "/collect", null, hold2Token);
        assertThat(collected.statusCode()).as("body=%s", collected.body()).isEqualTo(201);
        JsonNode loan = parse(collected);
        assertThat(loan.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(loan.path("copyId").asText()).isEqualTo(returnedCopyId);
        assertThat(loan.path("memberId").asText()).isEqualTo(HOLD_MEMBER2_ID.toString());
        assertThat(loan.path("sagaState").asText()).isEqualTo("COMPLETED");
        String newLoanId = loan.path("id").asText();
        JsonNode saga = parse(send("GET", "/sagas/" + loan.path("sagaId").asText(), null, hold2Token));
        List<String> toStates = new ArrayList<>();
        saga.path("transitions").forEach(transition -> toStates.add(transition.path("toState").asText()));
        assertThat(toStates).containsExactly(
                "STARTED", "MEMBER_VERIFIED", "COPIES_RESERVED", "LOAN_CREATED", "COMPLETED");
        assertThat(awaitEvent(newLoanId, "loan.borrowed", Duration.ofSeconds(20))).isNotNull();
        assertThat(CATALOG.availableCount(bookId)).isZero();

        JsonNode fulfilled = parse(send("GET", "/holds/" + member2HoldId, null, hold2Token));
        assertThat(fulfilled.path("status").asText()).isEqualTo("FULFILLED");
        assertThat(fulfilled.path("collectedAt").isNull()).isFalse();
        assertThat(send("POST", "/holds/" + member2HoldId + "/collect", null, hold2Token).statusCode())
                .isEqualTo(409);
    }

    @Test
    void expiredHoldReleasesCopyPassesToNextHoldAndEmitsEvents() throws Exception {
        resetHoldState();
        String hold1Token = CirculationTestTokens.memberToken(HOLD_MEMBER1);
        String hold2Token = CirculationTestTokens.memberToken(HOLD_MEMBER2);
        String librarianToken = CirculationTestTokens.librarianToken();
        UUID bookId = newBook(1);
        JsonNode borrowed = parse(send("POST", "/loans", borrowJson(bookId), hold1Token));
        String hold1 = parse(send("POST", "/holds", borrowJson(bookId), hold1Token)).path("id").asText();
        String hold2 = parse(send("POST", "/holds", borrowJson(bookId), hold2Token)).path("id").asText();

        assertThat(send("POST", "/loans/" + borrowed.path("id").asText() + "/return", null, hold1Token)
                .statusCode()).isEqualTo(200);
        JsonNode firstReady = parse(send("GET", "/holds/" + hold1, null, hold1Token));
        assertThat(firstReady.path("status").asText()).isEqualTo("READY");
        assertThat(parse(send("GET", "/holds/" + hold2, null, hold2Token)).path("position").asInt())
                .isEqualTo(1);
        GenericRecord firstReadyEvent = awaitHoldEvent(hold1, "hold.ready", Duration.ofSeconds(20));
        assertThat(text(payload(firstReadyEvent), "memberId")).isEqualTo(HOLD_MEMBER1_ID.toString());

        Instant firstExpiry = Instant.parse(firstReady.path("expiresAt").asText());
        assertThat(send("POST", "/holds/expiry/run?asOf=" + firstExpiry, null, hold1Token)
                .statusCode()).isEqualTo(403);
        assertThat(send("POST", "/holds/expiry/run?asOf=not-a-date", null, librarianToken)
                .statusCode()).isEqualTo(400);

        HttpResponse<String> run = send("POST", "/holds/expiry/run?asOf=" + firstExpiry, null, librarianToken);
        assertThat(run.statusCode()).as("body=%s", run.body()).isEqualTo(200);
        JsonNode runBody = parse(run);
        assertThat(runBody.path("holdsExpired").asInt()).isEqualTo(1);
        assertThat(runBody.path("holdsReady").asInt()).isEqualTo(1);

        JsonNode expired = parse(send("GET", "/holds/" + hold1, null, hold1Token));
        assertThat(expired.path("status").asText()).isEqualTo("EXPIRED");
        JsonNode secondReady = parse(send("GET", "/holds/" + hold2, null, hold2Token));
        assertThat(secondReady.path("status").asText()).isEqualTo("READY");
        assertThat(secondReady.path("copyId").isNull()).isFalse();
        assertThat(Instant.parse(secondReady.path("readyAt").asText())).isEqualTo(firstExpiry);
        assertThat(Instant.parse(secondReady.path("expiresAt").asText()))
                .isEqualTo(firstExpiry.plus(3, ChronoUnit.DAYS));
        assertThat(CATALOG.availableCount(bookId)).isZero();
        GenericRecord expiredEvent = awaitHoldEvent(hold1, "hold.expired", Duration.ofSeconds(20));
        assertThat(text(payload(expiredEvent), "status")).isEqualTo("EXPIRED");
        GenericRecord secondReadyEvent = awaitHoldEvent(hold2, "hold.ready", Duration.ofSeconds(20));
        assertThat(text(payload(secondReadyEvent), "memberId")).isEqualTo(HOLD_MEMBER2_ID.toString());

        Instant secondExpiry = Instant.parse(secondReady.path("expiresAt").asText());
        HttpResponse<String> secondRun = send("POST", "/holds/expiry/run?asOf=" + secondExpiry, null,
                librarianToken);
        assertThat(secondRun.statusCode()).isEqualTo(200);
        assertThat(parse(secondRun).path("holdsExpired").asInt()).isEqualTo(1);
        assertThat(parse(secondRun).path("holdsReady").asInt()).isZero();
        assertThat(CATALOG.availableCount(bookId)).isEqualTo(1);
        assertThat(parse(send("GET", "/holds/" + hold2, null, hold2Token)).path("status").asText())
                .isEqualTo("EXPIRED");
        GenericRecord secondExpiredEvent = awaitHoldEvent(hold2, "hold.expired", Duration.ofSeconds(20));
        assertThat(text(payload(secondExpiredEvent), "holdId")).isEqualTo(hold2);
    }

    @Test
    void holdCollectRunsBorrowChecksAndKeepsReadyHoldOnFailure() throws Exception {
        resetHoldState();
        String hold1Token = CirculationTestTokens.memberToken(HOLD_MEMBER1);
        String hold2Token = CirculationTestTokens.memberToken(HOLD_MEMBER2);
        UUID bookId = newBook(1);
        JsonNode borrowed = parse(send("POST", "/loans", borrowJson(bookId), hold1Token));
        String holdId = parse(send("POST", "/holds", borrowJson(bookId), hold2Token)).path("id").asText();
        send("POST", "/loans/" + borrowed.path("id").asText() + "/return", null, hold1Token);

        FINES_OUTSTANDING.put(HOLD_MEMBER2, 10L);
        try {
            HttpResponse<String> blocked = send("POST", "/holds/" + holdId + "/collect", null, hold2Token);
            assertThat(blocked.statusCode()).as("body=%s", blocked.body()).isEqualTo(409);
            assertThat(parse(blocked).path("detail").asText()).contains("unpaid fines");
        } finally {
            FINES_OUTSTANDING.remove(HOLD_MEMBER2);
        }
        assertThat(parse(send("GET", "/holds/" + holdId, null, hold2Token)).path("status").asText())
                .isEqualTo("READY");
        assertThat(CATALOG.availableCount(bookId)).isZero();

        FINES_UNAVAILABLE.set(true);
        try {
            assertThat(send("POST", "/holds/" + holdId + "/collect", null, hold2Token).statusCode())
                    .isEqualTo(503);
        } finally {
            FINES_UNAVAILABLE.set(false);
        }

        jdbc.sql("UPDATE holds SET expires_at = :past WHERE id = :id")
                .param("past", OffsetDateTime.now().minusDays(1))
                .param("id", UUID.fromString(holdId))
                .update();
        HttpResponse<String> expiredCollect = send("POST", "/holds/" + holdId + "/collect", null, hold2Token);
        assertThat(expiredCollect.statusCode()).isEqualTo(409);
        assertThat(parse(expiredCollect).path("detail").asText()).contains("expired");
        assertThat(jdbc.sql("SELECT count(*) FROM loans WHERE book_id = :bookId")
                .param("bookId", bookId).query(Long.class).single()).isEqualTo(1);
    }

    private void resetHoldState() throws Exception {
        jdbc.sql("DELETE FROM holds").update();
        for (String username : List.of(HOLD_MEMBER1, HOLD_MEMBER2)) {
            String token = CirculationTestTokens.memberToken(username);
            List<UUID> active = jdbc.sql("""
                    SELECT id FROM loans WHERE member_username = :username AND status = 'ACTIVE'
                    """).param("username", username).query(UUID.class).list();
            for (UUID loanId : active) {
                send("POST", "/loans/" + loanId + "/return", null, token);
            }
        }
    }

    @Test
    void commandsWithSameIdempotencyKeyReplayWithoutRepeatingSideEffects() throws Exception {
        resetHoldState();
        String hold1Token = CirculationTestTokens.memberToken(HOLD_MEMBER1);
        String hold2Token = CirculationTestTokens.memberToken(HOLD_MEMBER2);
        UUID bookId = newBook(2);
        int reserveBefore = CATALOG.reserveCalls();
        Map<String, String> headers = Map.of("Idempotency-Key", "borrow-key-" + bookId);

        HttpResponse<String> first = send("POST", "/loans", borrowJson(bookId), hold1Token, headers);
        assertThat(first.statusCode()).as("body=%s", first.body()).isEqualTo(201);
        JsonNode firstLoan = parse(first);
        assertThat(CATALOG.reserveCalls()).isEqualTo(reserveBefore + 1);
        assertThat(loanCount(bookId)).isEqualTo(1);

        HttpResponse<String> replay = send("POST", "/loans", borrowJson(bookId), hold1Token, headers);
        assertThat(replay.statusCode()).as("body=%s", replay.body()).isEqualTo(201);
        JsonNode replayedLoan = parse(replay);
        assertThat(replayedLoan.path("id").asText()).isEqualTo(firstLoan.path("id").asText());
        assertThat(replayedLoan.path("copyId").asText()).isEqualTo(firstLoan.path("copyId").asText());
        assertThat(CATALOG.reserveCalls()).isEqualTo(reserveBefore + 1);
        assertThat(loanCount(bookId)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE event_type = 'loan.borrowed' AND aggregate_id = :id")
                .param("id", UUID.fromString(firstLoan.path("id").asText()))
                .query(Long.class).single()).isEqualTo(1);

        assertThat(send("POST", "/loans", borrowJson(bookId), hold1Token,
                Map.of("Idempotency-Key", " ")).statusCode()).isEqualTo(400);
        assertThat(send("POST", "/loans", borrowJson(bookId), hold1Token,
                Map.of("Idempotency-Key", "k".repeat(129))).statusCode()).isEqualTo(400);

        HttpResponse<String> otherKey = send("POST", "/loans", borrowJson(bookId), hold1Token,
                Map.of("Idempotency-Key", "borrow-other-" + bookId));
        assertThat(otherKey.statusCode()).as("body=%s", otherKey.body()).isEqualTo(201);
        assertThat(parse(otherKey).path("id").asText())
                .isNotEqualTo(firstLoan.path("id").asText());
        assertThat(CATALOG.reserveCalls()).isEqualTo(reserveBefore + 2);
        assertThat(loanCount(bookId)).isEqualTo(2);

        UUID holdBook = newBook(1);
        assertThat(send("POST", "/loans", borrowJson(holdBook), hold1Token).statusCode()).isEqualTo(201);
        Map<String, String> holdHeaders = Map.of("Idempotency-Key", "hold-key-" + holdBook);
        HttpResponse<String> placed = send("POST", "/holds", borrowJson(holdBook), hold2Token, holdHeaders);
        assertThat(placed.statusCode()).as("body=%s", placed.body()).isEqualTo(201);
        HttpResponse<String> placedReplay = send("POST", "/holds", borrowJson(holdBook), hold2Token, holdHeaders);
        assertThat(placedReplay.statusCode()).as("body=%s", placedReplay.body()).isEqualTo(201);
        assertThat(parse(placedReplay).path("id").asText())
                .isEqualTo(parse(placed).path("id").asText());
        assertThat(parse(placedReplay).path("position").asInt()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM holds WHERE book_id = :bookId")
                .param("bookId", holdBook).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void auditLogChainsEventsVerifiesAndDetectsTamperingAndWritesMinIOAnchor() throws Exception {
        resetHoldState();
        jdbc.sql("DELETE FROM audit_record").update();
        String hold1Token = CirculationTestTokens.memberToken(HOLD_MEMBER1);
        String hold2Token = CirculationTestTokens.memberToken(HOLD_MEMBER2);
        String librarianToken = CirculationTestTokens.librarianToken();

        UUID bookId = newBook(1);
        JsonNode borrowed = parse(send("POST", "/loans", borrowJson(bookId), hold1Token));
        String loanId = borrowed.path("id").asText();
        String holdId = parse(send("POST", "/holds", borrowJson(bookId), hold2Token))
                .path("id").asText();
        assertThat(send("POST", "/loans/" + loanId + "/return", null, hold1Token).statusCode())
                .isEqualTo(200);
        HttpResponse<String> collected = send("POST", "/holds/" + holdId + "/collect", null, hold2Token);
        assertThat(collected.statusCode()).as("body=%s", collected.body()).isEqualTo(201);

        UUID fineId = UUID.randomUUID();
        String fineEventId = UUID.randomUUID().toString();
        publishFinePaid(fineEventId, fineId, HOLD_MEMBER1_ID, HOLD_MEMBER1);
        long deadline = System.currentTimeMillis() + 20_000;
        long fineRows = 0;
        while (System.currentTimeMillis() < deadline) {
            fineRows = jdbc.sql("""
                    SELECT count(*) FROM audit_record
                    WHERE event_type = 'fine.paid' AND source_event_id = :sourceEventId
                    """).param("sourceEventId", fineEventId).query(Long.class).single();
            if (fineRows > 0) {
                break;
            }
            Thread.sleep(150);
        }
        assertThat(fineRows).isEqualTo(1);
        publishFinePaid(fineEventId, fineId, HOLD_MEMBER1_ID, HOLD_MEMBER1);
        Thread.sleep(800);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM audit_record
                WHERE event_type = 'fine.paid' AND source_event_id = :sourceEventId
                """).param("sourceEventId", fineEventId).query(Long.class).single()).isEqualTo(1);

        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT id, seq, event_type, prev_hash, hash FROM audit_record ORDER BY seq
                """).query().listOfRows();
        List<String> eventTypes = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            eventTypes.add(String.valueOf(row.get("event_type")));
        }
        assertThat(eventTypes).containsExactlyInAnyOrder(
                "loan.borrowed", "hold.placed", "loan.returned", "hold.ready",
                "loan.borrowed", "hold.fulfilled", "fine.paid");
        assertThat(rows).hasSize(7);
        for (int index = 0; index < rows.size(); index++) {
            assertThat(((Number) rows.get(index).get("seq")).longValue()).isEqualTo(index + 1L);
            String expectedPrev = index == 0
                    ? com.microdemo.circulation.audit.AuditChain.GENESIS_HASH
                    : String.valueOf(rows.get(index - 1).get("hash")).trim();
            assertThat(String.valueOf(rows.get(index).get("prev_hash")).trim()).isEqualTo(expectedPrev);
        }

        assertThat(send("GET", "/audit", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/audit", null, hold1Token).statusCode()).isEqualTo(403);
        HttpResponse<String> listResponse = send("GET", "/audit", null, librarianToken);
        assertThat(listResponse.statusCode()).isEqualTo(200);
        JsonNode auditList = parse(listResponse);
        assertThat(auditList).hasSize(7);
        assertThat(auditList.get(0).path("seq").asLong()).isEqualTo(7);
        assertThat(auditList.get(0).path("hash").asText())
                .isEqualTo(String.valueOf(rows.get(6).get("hash")).trim());

        HttpResponse<String> verifyResponse = send("GET", "/audit/verify", null, librarianToken);
        assertThat(verifyResponse.statusCode()).isEqualTo(200);
        JsonNode verification = parse(verifyResponse);
        assertThat(verification.path("valid").asBoolean()).isTrue();
        assertThat(verification.path("recordsChecked").asLong()).isEqualTo(7);

        assertThat(send("POST", "/audit/anchors", null, hold1Token).statusCode()).isEqualTo(403);
        assertThat(send("POST", "/audit/anchors?asOf=not-a-date", null, librarianToken).statusCode())
                .isEqualTo(400);
        HttpResponse<String> anchorResponse = send("POST",
                "/audit/anchors?asOf=2026-04-01T00:00:00Z", null, librarianToken);
        assertThat(anchorResponse.statusCode()).as("body=%s", anchorResponse.body()).isEqualTo(200);
        JsonNode anchorJson = parse(anchorResponse);
        String latestHash = String.valueOf(rows.get(6).get("hash")).trim();
        assertThat(anchorJson.path("chainHead").asText()).isEqualTo(latestHash);
        assertThat(anchorJson.path("recordCount").asLong()).isEqualTo(7);
        assertThat(anchorJson.path("bucket").asText()).isEqualTo("audit-anchors");
        assertThat(anchorJson.path("key").asText()).isEqualTo("audit-anchors/2026-04-01.json");
        AuditAnchor stored = auditAnchorService.readAnchor(LocalDate.of(2026, 4, 1)).orElseThrow();
        assertThat(stored.chainHead()).isEqualTo(latestHash);
        assertThat(stored.recordCount()).isEqualTo(7);

        Map<String, Object> target = jdbc.sql("SELECT id, payload FROM audit_record WHERE seq = 3")
                .query().singleRow();
        UUID targetId = (UUID) target.get("id");
        jdbc.sql("UPDATE audit_record SET payload = :payload WHERE id = :id")
                .param("payload", String.valueOf(target.get("payload")) + "-TAMPERED")
                .param("id", targetId)
                .update();
        HttpResponse<String> tamperedVerification = send("GET", "/audit/verify", null, librarianToken);
        assertThat(tamperedVerification.statusCode()).isEqualTo(200);
        JsonNode tampered = parse(tamperedVerification);
        assertThat(tampered.path("valid").asBoolean()).isFalse();
        assertThat(tampered.path("tamperedPosition").asLong()).isEqualTo(3);
        assertThat(tampered.path("tamperedRecordId").asText()).isEqualTo(targetId.toString());
        assertThat(tampered.path("expectedHash").asText()).isNotEqualTo(tampered.path("actualHash").asText());
        assertThat(tampered.path("message").asText()).contains("Hash mismatch");
    }

    private void publishFinePaid(String eventId, UUID fineId, UUID memberId, String actor) throws Exception {
        String schemaJson = new ClassPathResource("avro/fine-event.avsc")
                .getContentAsString(StandardCharsets.UTF_8);
        Schema schema = new Schema.Parser().parse(schemaJson);
        GenericRecord payload = new GenericData.Record(schema.getField("payload").schema());
        payload.put("eventType", "fine.paid");
        payload.put("fineId", fineId.toString());
        payload.put("memberId", memberId.toString());
        payload.put("loanId", UUID.randomUUID().toString());
        payload.put("bookId", UUID.randomUUID().toString());
        payload.put("copyId", UUID.randomUUID().toString());
        payload.put("amount", 15L);
        payload.put("outstanding", 0L);
        payload.put("currency", "INR");
        payload.put("days", 3);
        payload.put("status", "PAID");
        GenericRecord record = new GenericData.Record(schema);
        record.put("eventId", eventId);
        record.put("occurredAt", Instant.now().toString());
        record.put("actor", actor);
        record.put("correlationId", "corr-" + eventId);
        record.put("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
        record.put("schemaVersion", 1);
        record.put("payload", payload);
        SchemaRegistryClient client = new SchemaRegistryClient(schemaRegistryUrl, json);
        int schemaId = client.register("fines.events-value", schemaJson);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0);
        out.write((schemaId >>> 24) & 0xFF);
        out.write((schemaId >>> 16) & 0xFF);
        out.write((schemaId >>> 8) & 0xFF);
        out.write(schemaId & 0xFF);
        BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(out, null);
        new GenericDatumWriter<GenericRecord>(record.getSchema()).write(record, encoder);
        encoder.flush();
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers());
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        try (KafkaProducer<String, byte[]> producer = new KafkaProducer<>(properties)) {
            producer.send(new ProducerRecord<>("fines.events", eventId, out.toByteArray()))
                    .get(15, java.util.concurrent.TimeUnit.SECONDS);
        }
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
        assertThat(doc.path("paths").has("/holds")).isTrue();
        assertThat(doc.path("paths").has("/holds/{id}")).isTrue();
        assertThat(doc.path("paths").has("/holds/{id}/collect")).isTrue();
        assertThat(doc.path("paths").has("/holds/expiry/run")).isTrue();
        assertThat(doc.path("paths").has("/audit")).isTrue();
        assertThat(doc.path("paths").has("/audit/verify")).isTrue();
        assertThat(doc.path("paths").has("/audit/anchors")).isTrue();
        assertThat(doc.path("info").path("description").asText())
                .contains("14-day", "STARTED", "COMPLETED", "FAILED", "ACTIVE", "RETURNED",
                        "unpaid fines", "COMPENSATING", "COMPENSATED", "FIFO", "Redis distributed lock",
                        "hold.ready", "hold.expired", "EXPIRED", "SHA-256", "audit", "MinIO");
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

    private GenericRecord awaitHoldEvent(String holdId, String eventType, Duration timeout) throws Exception {
        return awaitEvent(record -> {
            GenericRecord payload = payload(record);
            return holdId.equals(text(payload, "holdId"))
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
