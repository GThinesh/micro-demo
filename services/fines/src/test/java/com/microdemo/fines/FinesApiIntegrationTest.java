package com.microdemo.fines;

import com.microdemo.fines.events.CirculationEventSchema;
import com.microdemo.fines.events.EventBackendException;
import com.microdemo.fines.events.FineEventSchema;
import com.microdemo.fines.events.SchemaRegistryClient;
import com.microdemo.fines.tools.DlqInspector;
import com.microdemo.fines.tools.FinesEventVerifier;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class FinesApiIntegrationTest {

    private static final UUID MEMBER1_ID = UUID.fromString("11111111-aaaa-4111-8111-111111111111");
    private static final UUID MEMBER2_ID = UUID.fromString("22222222-bbbb-4222-8222-222222222222");
    private static final Map<String, UUID> USERNAMES = Map.of(
            "member1", MEMBER1_ID,
            "member2", MEMBER2_ID);
    private static final Map<UUID, String> MEMBER_STATUS = new ConcurrentHashMap<>();
    private static final Map<UUID, AtomicInteger> DELINQUENT_CALLS = new ConcurrentHashMap<>();
    private static final AtomicBoolean MEMBERS_UNAVAILABLE = new AtomicBoolean();
    private static final AtomicBoolean DELINQUENT_UNAVAILABLE = new AtomicBoolean();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpServer STUB_HTTP = startStubHttpServer();
    private static final String TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16.16-alpine")
            .withDatabaseName("fines")
            .withUsername("fines")
            .withPassword("fines");

    @Container
    static final RedpandaContainer REDPANDA = new RedpandaContainer(
            DockerImageName.parse("docker.io/redpandadata/redpanda:v25.3.18")
                    .asCompatibleSubstituteFor("docker.redpanda.com/redpandadata/redpanda"));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", FinesTestTokens::jwksUri);
        registry.add("fines.members.base-url",
                () -> "http://127.0.0.1:" + STUB_HTTP.getAddress().getPort() + "/api/members");
        registry.add("fines.events.kafka-bootstrap-servers", FinesApiIntegrationTest::bootstrapServers);
        registry.add("fines.events.schema-registry-url", REDPANDA::getSchemaRegistryAddress);
        registry.add("fines.events.poll-interval-ms", () -> "100");
        registry.add("fines.outbox.poll-interval-ms", () -> "150");
        registry.add("fines.accrual.interval-ms", () -> "3600000");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    FineEventSchema fineEventSchema;

    @Autowired
    CirculationEventSchema circulationEventSchema;

    @Autowired
    SchemaRegistryClient schemaRegistry;

    @Value("${fines.events.schema-registry-url}")
    String schemaRegistryUrl;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();
    private static volatile boolean circulationSchemaRegistered;
    private static volatile int circulationSchemaId;

    @AfterAll
    static void stopStubs() {
        MEMBERS_UNAVAILABLE.set(false);
        DELINQUENT_UNAVAILABLE.set(false);
        STUB_HTTP.stop(0);
    }

    @BeforeEach
    void resetState() {
        jdbc.sql("""
                TRUNCATE TABLE payments, fines, active_loan, processed_event, member_delinquency,
                outbox, idempotency_key
                """)
                .update();
        MEMBER_STATUS.put(MEMBER1_ID, "ACTIVE");
        MEMBER_STATUS.put(MEMBER2_ID, "ACTIVE");
        DELINQUENT_CALLS.clear();
        MEMBERS_UNAVAILABLE.set(false);
        DELINQUENT_UNAVAILABLE.set(false);
    }

    private static String bootstrapServers() {
        return REDPANDA.getBootstrapServers().replace("PLAINTEXT://", "");
    }

    private static HttpServer startStubHttpServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", FinesApiIntegrationTest::handleStub);
            server.start();
            return server;
        } catch (IOException error) {
            throw new IllegalStateException("Unable to start test stub HTTP server", error);
        }
    }

    private static void handleStub(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            if (path.startsWith("/api/members/internal/by-username/")
                    && "GET".equals(exchange.getRequestMethod())) {
                handleIdentityByUsername(exchange, path);
                return;
            }
            if (path.startsWith("/api/members/internal/") && path.endsWith("/delinquent")
                    && "POST".equals(exchange.getRequestMethod())) {
                handleInternalDelinquent(exchange, path);
                return;
            }
            respond(exchange, 404, "{\"detail\":\"not found\"}");
        } catch (RuntimeException error) {
            respond(exchange, 500, "{\"detail\":\"stub error\"}");
        }
    }

    private static void handleIdentityByUsername(HttpExchange exchange, String path) throws IOException {
        if (MEMBERS_UNAVAILABLE.get()) {
            respond(exchange, 503, "{\"detail\":\"members unavailable\"}");
            return;
        }
        String username = java.net.URLDecoder.decode(
                path.substring("/api/members/internal/by-username/".length()),
                StandardCharsets.UTF_8);
        UUID id = USERNAMES.get(username);
        if (id == null) {
            respond(exchange, 404, "{\"detail\":\"no member profile\"}");
            return;
        }
        respond(exchange, 200, JSON.writeValueAsString(Map.of(
                "id", id.toString(),
                "username", username,
                "status", MEMBER_STATUS.getOrDefault(id, "ACTIVE"))));
    }

    private static void handleInternalDelinquent(HttpExchange exchange, String path) throws IOException {
        if (DELINQUENT_UNAVAILABLE.get()) {
            respond(exchange, 503, "{\"detail\":\"members unavailable\"}");
            return;
        }
        String segment = path.substring("/api/members/internal/".length(), path.length() - "/delinquent".length());
        UUID id;
        try {
            id = UUID.fromString(segment);
        } catch (IllegalArgumentException error) {
            respond(exchange, 400, "{\"detail\":\"bad id\"}");
            return;
        }
        if (!USERNAMES.containsValue(id)) {
            respond(exchange, 404, "{\"detail\":\"member not found\"}");
            return;
        }
        DELINQUENT_CALLS.computeIfAbsent(id, key -> new AtomicInteger()).incrementAndGet();
        boolean changed;
        String status;
        synchronized (MEMBER_STATUS) {
            String previous = MEMBER_STATUS.getOrDefault(id, "ACTIVE");
            if ("ACTIVE".equals(previous)) {
                MEMBER_STATUS.put(id, "DELINQUENT");
                status = "DELINQUENT";
                changed = true;
            } else {
                status = previous;
                changed = false;
            }
        }
        String username = USERNAMES.entrySet().stream()
                .filter(entry -> entry.getValue().equals(id))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse("unknown");
        respond(exchange, 200, JSON.writeValueAsString(Map.of(
                "id", id.toString(), "username", username, "status", status, "changed", changed)));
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

    private static synchronized int circulationSchemaId() {
        if (!circulationSchemaRegistered) {
            throw new IllegalStateException("Circulation schema not registered yet");
        }
        return circulationSchemaId;
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + "/api/fines" + path);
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

    private String accrualPath(Instant asOf) {
        return "/accrual/run?asOf=" + URLEncoder.encode(asOf.toString(), StandardCharsets.UTF_8);
    }

    private void publishRaw(String topic, byte[] value) throws Exception {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers());
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        try (KafkaProducer<String, byte[]> producer = new KafkaProducer<>(props)) {
            producer.send(new ProducerRecord<>(topic, "raw-poison", value)).get(15, TimeUnit.SECONDS);
        }
    }

    private void publishBorrowedWithoutDueAt(String eventId, UUID loanId, UUID memberId, UUID bookId,
                                             UUID copyId) throws Exception {
        awaitSchemaRegistry();
        synchronized (FinesApiIntegrationTest.class) {
            if (!circulationSchemaRegistered) {
                String schemaJson = new ClassPathResource("avro/circulation-event.avsc")
                        .getContentAsString(StandardCharsets.UTF_8);
                circulationSchemaId = schemaRegistry.register("circulation.events-value", schemaJson);
                circulationSchemaRegistered = true;
            }
        }
        Schema schema = circulationEventSchema.schema();
        GenericRecord payload = new GenericData.Record(schema.getField("payload").schema());
        payload.put("eventType", "loan.borrowed");
        payload.put("loanId", loanId.toString());
        payload.put("memberId", memberId.toString());
        payload.put("bookId", bookId.toString());
        payload.put("copyId", copyId.toString());
        payload.put("sagaId", UUID.randomUUID().toString());
        payload.put("status", "ACTIVE");
        payload.put("dueAt", null);
        payload.put("returnedAt", null);
        GenericRecord record = new GenericData.Record(schema);
        record.put("eventId", eventId);
        record.put("occurredAt", Instant.now().toString());
        record.put("actor", "system");
        record.put("correlationId", "corr-" + loanId);
        record.put("traceparent", TRACE);
        record.put("schemaVersion", 1);
        record.put("payload", payload);
        byte[] value = encodeFramed(record, circulationSchemaId());
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers());
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        try (KafkaProducer<String, byte[]> producer = new KafkaProducer<>(props)) {
            producer.send(new ProducerRecord<>("circulation.events", loanId.toString(), value))
                    .get(15, TimeUnit.SECONDS);
        }
    }

    private boolean matchesEvent(ConsumerRecord<String, byte[]> record, String eventId) {
        try {
            return eventId.equals(circulationEventSchema
                    .decode(record.value(), schemaRegistry::fetchSchema).eventId());
        } catch (RuntimeException error) {
            return false;
        }
    }

    private static String header(ConsumerRecord<String, byte[]> record, String name) {
        var header = record.headers().lastHeader(name);
        return header == null || header.value() == null
                ? null
                : new String(header.value(), StandardCharsets.UTF_8);
    }

    private List<ConsumerRecord<String, byte[]>> awaitTopicRecords(
            String topic, Predicate<List<ConsumerRecord<String, byte[]>>> done, Duration timeout)
            throws Exception {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "fines-dlq-test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        Map<String, ConsumerRecord<String, byte[]>> unique = new LinkedHashMap<>();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(props)) {
            boolean assigned = false;
            while (System.currentTimeMillis() < deadline) {
                if (!assigned) {
                    List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                            .map(info -> new TopicPartition(info.topic(), info.partition()))
                            .toList();
                    if (partitions.isEmpty()) {
                        Thread.sleep(200);
                        continue;
                    }
                    consumer.assign(partitions);
                    consumer.seekToBeginning(partitions);
                    assigned = true;
                }
                ConsumerRecords<String, byte[]> records = consumer.poll(Duration.ofMillis(300));
                for (ConsumerRecord<String, byte[]> record : records) {
                    unique.putIfAbsent(record.topic() + "-" + record.partition() + "-" + record.offset(), record);
                }
                List<ConsumerRecord<String, byte[]>> snapshot = new ArrayList<>(unique.values());
                if (done.test(snapshot)) {
                    return snapshot;
                }
            }
        }
        throw new AssertionError("Timed out waiting for records on topic " + topic);
    }

    private void publishBorrowed(UUID loanId, UUID memberId, UUID bookId, UUID copyId, Instant dueAt)
            throws Exception {
        publishBorrowed(UUID.randomUUID().toString(), loanId, memberId, bookId, copyId, dueAt);
    }

    private void publishBorrowed(String eventId, UUID loanId, UUID memberId, UUID bookId, UUID copyId,
                                 Instant dueAt) throws Exception {
        publishCirculationEvent(eventId, "loan.borrowed", loanId, memberId, bookId, copyId, dueAt, null,
                Instant.now().toString());
    }

    private void publishReturned(UUID loanId, UUID memberId, UUID bookId, UUID copyId, Instant dueAt,
                                 Instant returnedAt) throws Exception {
        publishReturned(UUID.randomUUID().toString(), loanId, memberId, bookId, copyId, dueAt, returnedAt);
    }

    private void publishReturned(String eventId, UUID loanId, UUID memberId, UUID bookId, UUID copyId,
                                 Instant dueAt, Instant returnedAt) throws Exception {
        publishCirculationEvent(eventId, "loan.returned", loanId, memberId, bookId, copyId, dueAt, returnedAt,
                Instant.now().toString());
    }

    private void publishCirculationEvent(String eventId, String eventType, UUID loanId, UUID memberId,
                                         UUID bookId, UUID copyId, Instant dueAt, Instant returnedAt,
                                         String occurredAt) throws Exception {
        awaitSchemaRegistry();
        synchronized (FinesApiIntegrationTest.class) {
            if (!circulationSchemaRegistered) {
                String schemaJson = new ClassPathResource("avro/circulation-event.avsc")
                        .getContentAsString(StandardCharsets.UTF_8);
                circulationSchemaId = schemaRegistry.register("circulation.events-value", schemaJson);
                circulationSchemaRegistered = true;
            }
        }
        Schema schema = circulationEventSchema.schema();
        Schema payloadSchema = schema.getField("payload").schema();
        GenericRecord payload = new GenericData.Record(payloadSchema);
        payload.put("eventType", eventType);
        payload.put("loanId", loanId.toString());
        payload.put("memberId", memberId.toString());
        payload.put("bookId", bookId.toString());
        payload.put("copyId", copyId.toString());
        payload.put("sagaId", UUID.randomUUID().toString());
        payload.put("status", "loan.borrowed".equals(eventType) ? "ACTIVE" : "RETURNED");
        payload.put("dueAt", dueAt.toString());
        payload.put("returnedAt", returnedAt == null ? null : returnedAt.toString());

        GenericRecord record = new GenericData.Record(schema);
        record.put("eventId", eventId);
        record.put("occurredAt", occurredAt);
        record.put("actor", "system");
        record.put("correlationId", "corr-" + loanId);
        record.put("traceparent", TRACE);
        record.put("schemaVersion", 1);
        record.put("payload", payload);

        byte[] value = encodeFramed(record, circulationSchemaId());
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers());
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        try (KafkaProducer<String, byte[]> producer = new KafkaProducer<>(props)) {
            producer.send(new ProducerRecord<>("circulation.events", loanId.toString(), value))
                    .get(15, TimeUnit.SECONDS);
        }
    }

    private static byte[] encodeFramed(GenericRecord record, int schemaId) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0);
        out.write((schemaId >>> 24) & 0xFF);
        out.write((schemaId >>> 16) & 0xFF);
        out.write((schemaId >>> 8) & 0xFF);
        out.write(schemaId & 0xFF);
        BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(out, null);
        new GenericDatumWriter<GenericRecord>(record.getSchema()).write(record, encoder);
        encoder.flush();
        return out.toByteArray();
    }

    private void awaitTrackedLoan(UUID loanId, Duration timeout) throws Exception {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            Long count = jdbc.sql("SELECT count(*) FROM active_loan WHERE loan_id = :loanId")
                    .param("loanId", loanId).query(Long.class).single();
            if (count != null && count > 0) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Loan " + loanId + " was not tracked within " + timeout);
    }

    private JsonNode awaitFineForLoan(UUID loanId, Duration timeout) throws Exception {
        return awaitFineForLoan(loanId, "member1", timeout);
    }

    private JsonNode awaitFineForLoan(UUID loanId, String username, Duration timeout) throws Exception {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            String token = FinesTestTokens.memberToken(username);
            JsonNode body = parse(send("GET", "/me", null, token));
            for (JsonNode fine : body.path("fines")) {
                if (loanId.toString().equals(fine.path("loanId").asText())) {
                    return fine;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Fine for loan " + loanId + " was not observed within " + timeout);
    }

    private GenericRecord awaitFineEvent(Predicate<GenericRecord> matcher, Duration timeout) throws Exception {
        List<GenericRecord> found = collectFineEvents(matcher, 1, timeout);
        if (found.isEmpty()) {
            throw new AssertionError("Expected fine event was not observed within " + timeout);
        }
        return found.get(0);
    }

    private List<GenericRecord> collectFineEvents(Predicate<GenericRecord> matcher, int expected,
                                                  Duration timeout) throws Exception {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers());
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "fines-test-" + UUID.randomUUID());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        SchemaRegistryClient reader = new SchemaRegistryClient(schemaRegistryUrl, json);
        List<GenericRecord> found = new ArrayList<>();
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(properties)) {
            List<TopicPartition> partitions = List.of();
            while (partitions.isEmpty() && System.currentTimeMillis() < deadline) {
                partitions = consumer.partitionsFor("fines.events").stream()
                        .map(info -> new TopicPartition(info.topic(), info.partition()))
                        .toList();
                if (partitions.isEmpty()) {
                    Thread.sleep(200);
                }
            }
            if (partitions.isEmpty()) {
                return found;
            }
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            while (System.currentTimeMillis() < deadline && found.size() < expected) {
                ConsumerRecords<String, byte[]> records = consumer.poll(Duration.ofMillis(200));
                for (ConsumerRecord<String, byte[]> record : records) {
                    GenericRecord decoded = fineEventSchema.decode(record.value(), reader::fetchSchema).record();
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
        long deadline = System.currentTimeMillis() + 20_000;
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

    private static long number(GenericRecord record, String field) {
        return ((Number) record.get(field)).longValue();
    }

    @Test
    void accrualAccruesPerOverdueDayIsIdempotentAndEmitsFineAccrued() throws Exception {
        UUID loanId = UUID.randomUUID();
        UUID bookId = UUID.randomUUID();
        UUID copyId = UUID.randomUUID();
        Instant dueAt = Instant.parse("2026-01-10T00:00:00Z");
        publishBorrowed(loanId, MEMBER1_ID, bookId, copyId, dueAt);
        awaitTrackedLoan(loanId, Duration.ofSeconds(20));

        String librarian = FinesTestTokens.librarianToken();
        String member = FinesTestTokens.memberToken("member1");
        String correlation = "corr-accrual-" + loanId;

        JsonNode beforeDue = parse(send("POST", accrualPath(dueAt), null, librarian));
        assertThat(beforeDue.path("loansProcessed").asInt()).isEqualTo(1);
        assertThat(beforeDue.path("finesAccrued").asInt()).isZero();
        assertThat(beforeDue.path("totalAccrued").asLong()).isZero();

        Instant twoDaysOverdue = dueAt.plus(Duration.ofDays(1)).plus(Duration.ofHours(1));
        HttpResponse<String> first = send("POST", accrualPath(twoDaysOverdue), null, librarian,
                Map.of("X-Correlation-ID", correlation, "traceparent", TRACE));
        assertThat(first.statusCode()).as("body=%s", first.body()).isEqualTo(200);
        JsonNode run = parse(first);
        assertThat(run.path("asOf").asText()).isEqualTo(twoDaysOverdue.toString());
        assertThat(run.path("finesAccrued").asInt()).isEqualTo(1);
        assertThat(run.path("totalAccrued").asLong()).isEqualTo(10);
        assertThat(run.path("delinquentMembers")).isEmpty();

        JsonNode me = parse(send("GET", "/me", null, member));
        assertThat(me.path("memberId").asText()).isEqualTo(MEMBER1_ID.toString());
        assertThat(me.path("totalOutstanding").asLong()).isEqualTo(10);
        assertThat(me.path("currency").asText()).isEqualTo("INR");
        assertThat(me.path("dailyRate").asLong()).isEqualTo(5);
        assertThat(me.path("delinquencyThreshold").asLong()).isEqualTo(200);
        assertThat(me.path("delinquent").asBoolean()).isFalse();
        assertThat(me.path("fines")).hasSize(1);
        JsonNode fine = me.path("fines").get(0);
        String fineId = fine.path("id").asText();
        assertThat(fine.path("loanId").asText()).isEqualTo(loanId.toString());
        assertThat(fine.path("memberId").asText()).isEqualTo(MEMBER1_ID.toString());
        assertThat(fine.path("bookId").asText()).isEqualTo(bookId.toString());
        assertThat(fine.path("copyId").asText()).isEqualTo(copyId.toString());
        assertThat(fine.path("dailyRate").asLong()).isEqualTo(5);
        assertThat(fine.path("accruedDays").asInt()).isEqualTo(2);
        assertThat(fine.path("accruedAmount").asLong()).isEqualTo(10);
        assertThat(fine.path("paidAmount").asLong()).isZero();
        assertThat(fine.path("outstanding").asLong()).isEqualTo(10);
        assertThat(fine.path("currency").asText()).isEqualTo("INR");
        assertThat(fine.path("status").asText()).isEqualTo("UNPAID");

        // Same asOf again: no double accrual and no extra event.
        JsonNode repeated = parse(send("POST", accrualPath(twoDaysOverdue), null, librarian));
        assertThat(repeated.path("finesAccrued").asInt()).isZero();
        assertThat(repeated.path("totalAccrued").asLong()).isZero();

        Instant threeDaysOverdue = dueAt.plus(Duration.ofDays(3));
        JsonNode thirdDay = parse(send("POST", accrualPath(threeDaysOverdue), null, librarian));
        assertThat(thirdDay.path("finesAccrued").asInt()).isEqualTo(1);
        assertThat(thirdDay.path("totalAccrued").asLong()).isEqualTo(5);

        JsonNode afterThird = parse(send("GET", "/me", null, member));
        JsonNode updatedFine = afterThird.path("fines").get(0);
        assertThat(updatedFine.path("id").asText()).isEqualTo(fineId);
        assertThat(updatedFine.path("accruedDays").asInt()).isEqualTo(3);
        assertThat(updatedFine.path("accruedAmount").asLong()).isEqualTo(15);
        assertThat(updatedFine.path("outstanding").asLong()).isEqualTo(15);
        assertThat(afterThird.path("totalOutstanding").asLong()).isEqualTo(15);

        JsonNode summary = parse(send("GET", "/me/summary", null, member));
        assertThat(summary.path("totalOutstanding").asLong()).isEqualTo(15);
        assertThat(summary.path("currency").asText()).isEqualTo("INR");
        assertThat(summary.path("delinquencyThreshold").asLong()).isEqualTo(200);
        assertThat(summary.path("delinquent").asBoolean()).isFalse();

        List<GenericRecord> events = collectFineEvents(record -> {
            GenericRecord p = payload(record);
            return fineId.equals(text(p, "fineId")) && "fine.accrued".equals(text(p, "eventType"));
        }, 2, Duration.ofSeconds(20));
        assertThat(events).hasSize(2);
        GenericRecord firstEvent = events.get(0);
        assertThat(text(firstEvent, "actor")).isEqualTo("librarian1");
        assertThat(text(firstEvent, "correlationId")).isEqualTo(correlation);
        assertThat(text(firstEvent, "traceparent")).isEqualTo(TRACE);
        assertThat(((Number) firstEvent.get("schemaVersion")).intValue()).isEqualTo(1);
        assertThat(UUID.fromString(text(firstEvent, "eventId"))).isNotNull();
        assertThat(Instant.parse(text(firstEvent, "occurredAt"))).isBetween(
                Instant.now().minusSeconds(600), Instant.now().plusSeconds(10));
        GenericRecord firstPayload = payload(firstEvent);
        assertThat(text(firstPayload, "eventType")).isEqualTo("fine.accrued");
        assertThat(text(firstPayload, "fineId")).isEqualTo(fineId);
        assertThat(text(firstPayload, "memberId")).isEqualTo(MEMBER1_ID.toString());
        assertThat(text(firstPayload, "loanId")).isEqualTo(loanId.toString());
        assertThat(text(firstPayload, "bookId")).isEqualTo(bookId.toString());
        assertThat(text(firstPayload, "copyId")).isEqualTo(copyId.toString());
        assertThat(number(firstPayload, "amount")).isEqualTo(10);
        assertThat(number(firstPayload, "outstanding")).isEqualTo(10);
        assertThat(text(firstPayload, "currency")).isEqualTo("INR");
        assertThat(((Number) firstPayload.get("days")).intValue()).isEqualTo(2);
        assertThat(text(firstPayload, "status")).isEqualTo("UNPAID");
        List<String> payloadFields = firstPayload.getSchema().getFields().stream()
                .map(Schema.Field::name).toList();
        assertThat(payloadFields).doesNotContain("username", "email", "phone", "address");
        GenericRecord secondPayload = payload(events.get(1));
        assertThat(number(secondPayload, "amount")).isEqualTo(5);
        assertThat(number(secondPayload, "outstanding")).isEqualTo(15);
        assertThat(((Number) secondPayload.get("days")).intValue()).isEqualTo(3);
    }

    @Test
    void duplicateCirculationEventsAreProcessedOnce() throws Exception {
        UUID loanId = UUID.randomUUID();
        UUID bookId = UUID.randomUUID();
        UUID copyId = UUID.randomUUID();
        Instant dueAt = Instant.parse("2026-02-01T00:00:00Z");
        String eventId = UUID.randomUUID().toString();
        publishBorrowed(eventId, loanId, MEMBER1_ID, bookId, copyId, dueAt);
        publishBorrowed(eventId, loanId, MEMBER1_ID, bookId, copyId, dueAt);
        awaitTrackedLoan(loanId, Duration.ofSeconds(20));
        long processed = jdbc.sql("SELECT count(*) FROM processed_event WHERE event_id = :id")
                .param("id", UUID.fromString(eventId)).query(Long.class).single();
        assertThat(processed).isEqualTo(1);
        Long tracked = jdbc.sql("SELECT count(*) FROM active_loan WHERE loan_id = :loanId")
                .param("loanId", loanId).query(Long.class).single();
        assertThat(tracked).isEqualTo(1);

        String returnedEventId = UUID.randomUUID().toString();
        publishReturned(returnedEventId, loanId, MEMBER1_ID, bookId, copyId, dueAt,
                dueAt.plus(Duration.ofDays(2)));
        awaitFineForLoan(loanId, Duration.ofSeconds(20));
        publishReturned(returnedEventId, loanId, MEMBER1_ID, bookId, copyId, dueAt,
                dueAt.plus(Duration.ofDays(2)));
        Thread.sleep(500);
        JsonNode me = parse(send("GET", "/me", null, FinesTestTokens.memberToken("member1")));
        assertThat(me.path("fines")).hasSize(1);
        assertThat(me.path("fines").get(0).path("accruedDays").asInt()).isEqualTo(2);
        assertThat(me.path("fines").get(0).path("outstanding").asLong()).isEqualTo(10);
        Long processedReturned = jdbc.sql("SELECT count(*) FROM processed_event WHERE event_id = :id")
                .param("id", UUID.fromString(returnedEventId)).query(Long.class).single();
        assertThat(processedReturned).isEqualTo(1);
    }

    @Test
    void returnedLateLoanAccruesFinalFineAndReturnedOnTimeCreatesNoFine() throws Exception {
        UUID loanLate = UUID.randomUUID();
        UUID lateBook = UUID.randomUUID();
        UUID lateCopy = UUID.randomUUID();
        Instant dueAt = Instant.parse("2026-01-01T00:00:00Z");
        publishBorrowed(loanLate, MEMBER2_ID, lateBook, lateCopy, dueAt);
        awaitTrackedLoan(loanLate, Duration.ofSeconds(20));

        Instant returnedAt = dueAt.plus(Duration.ofDays(3));
        publishReturned(loanLate, MEMBER2_ID, lateBook, lateCopy, dueAt, returnedAt);
        JsonNode fine = awaitFineForLoan(loanLate, "member2", Duration.ofSeconds(20));
        assertThat(fine.path("accruedDays").asInt()).isEqualTo(3);
        assertThat(fine.path("accruedAmount").asLong()).isEqualTo(15);
        assertThat(fine.path("outstanding").asLong()).isEqualTo(15);
        assertThat(fine.path("status").asText()).isEqualTo("UNPAID");
        String fineId = fine.path("id").asText();

        GenericRecord event = awaitFineEvent(record -> {
            GenericRecord p = payload(record);
            return fineId.equals(text(p, "fineId")) && "fine.accrued".equals(text(p, "eventType"));
        }, Duration.ofSeconds(20));
        assertThat(text(event, "actor")).isEqualTo("system");
        assertThat(text(event, "correlationId")).isEqualTo("corr-" + loanLate);
        GenericRecord eventPayload = payload(event);
        assertThat(number(eventPayload, "amount")).isEqualTo(15);
        assertThat(number(eventPayload, "outstanding")).isEqualTo(15);
        assertThat(((Number) eventPayload.get("days")).intValue()).isEqualTo(3);

        // Returned loans are closed: later accrual runs do not add more days.
        JsonNode run = parse(send("POST", accrualPath(Instant.parse("2026-03-01T00:00:00Z")),
                null, FinesTestTokens.librarianToken()));
        assertThat(run.path("loansProcessed").asInt()).isZero();
        assertThat(run.path("finesAccrued").asInt()).isZero();

        JsonNode member2 = parse(send("GET", "/me", null, FinesTestTokens.memberToken("member2")));
        assertThat(member2.path("fines")).hasSize(1);
        assertThat(member2.path("totalOutstanding").asLong()).isEqualTo(15);

        // Returned on time: no fine row for the second loan.
        UUID loanOnTime = UUID.randomUUID();
        Instant futureDue = Instant.parse("2026-01-10T00:00:00Z");
        publishBorrowed(loanOnTime, MEMBER2_ID, UUID.randomUUID(), UUID.randomUUID(), futureDue);
        awaitTrackedLoan(loanOnTime, Duration.ofSeconds(20));
        publishReturned(loanOnTime, MEMBER2_ID, UUID.randomUUID(), UUID.randomUUID(), futureDue,
                Instant.parse("2026-01-05T00:00:00Z"));
        long deadline = System.currentTimeMillis() + 10_000;
        String onTimeStatus = null;
        while (System.currentTimeMillis() < deadline) {
            onTimeStatus = jdbc.sql("SELECT status FROM active_loan WHERE loan_id = :loanId")
                    .param("loanId", loanOnTime).query(String.class).optional().orElse(null);
            if ("RETURNED".equals(onTimeStatus)) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(onTimeStatus).isEqualTo("RETURNED");
        Thread.sleep(300);
        Long onTimeFines = jdbc.sql("SELECT count(*) FROM fines WHERE loan_id = :loanId")
                .param("loanId", loanOnTime).query(Long.class).single();
        assertThat(onTimeFines).isZero();
    }

    @Test
    void payingFineClearsBalanceEmitsPaidEventAndRejectsInvalidPayments() throws Exception {
        UUID loanId = UUID.randomUUID();
        Instant dueAt = Instant.parse("2026-01-01T00:00:00Z");
        publishBorrowed(loanId, MEMBER1_ID, UUID.randomUUID(), UUID.randomUUID(), dueAt);
        awaitTrackedLoan(loanId, Duration.ofSeconds(20));
        parse(send("POST", accrualPath(dueAt.plus(Duration.ofHours(60))), null,
                FinesTestTokens.librarianToken()));
        JsonNode fine = awaitFineForLoan(loanId, Duration.ofSeconds(20));
        String fineId = fine.path("id").asText();
        assertThat(fine.path("accruedDays").asInt()).isEqualTo(3);
        assertThat(fine.path("outstanding").asLong()).isEqualTo(15);

        String member1 = FinesTestTokens.memberToken("member1");
        String member2 = FinesTestTokens.memberToken("member2");
        String librarian = FinesTestTokens.librarianToken();
        String admin = FinesTestTokens.adminToken();

        assertThat(send("POST", "/" + fineId + "/pay", null, null).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/" + fineId + "/pay", null, member2).statusCode()).isEqualTo(403);
        assertThat(send("GET", "/" + fineId, null, member2).statusCode()).isEqualTo(403);
        assertThat(send("GET", "/" + fineId, null, member1).statusCode()).isEqualTo(200);
        assertThat(send("GET", "/" + UUID.randomUUID(), null, member1).statusCode()).isEqualTo(404);

        String correlation = "corr-pay-" + fineId;
        HttpResponse<String> paidResponse = send("POST", "/" + fineId + "/pay", null, member1,
                Map.of("X-Correlation-ID", correlation, "traceparent", TRACE));
        assertThat(paidResponse.statusCode()).as("body=%s", paidResponse.body()).isEqualTo(200);
        JsonNode paid = parse(paidResponse);
        assertThat(paid.path("status").asText()).isEqualTo("PAID");
        assertThat(paid.path("paidAmount").asLong()).isEqualTo(15);
        assertThat(paid.path("outstanding").asLong()).isZero();
        assertThat(paid.path("accruedDays").asInt()).isEqualTo(3);

        JsonNode me = parse(send("GET", "/me", null, member1));
        assertThat(me.path("totalOutstanding").asLong()).isZero();
        assertThat(me.path("fines").get(0).path("status").asText()).isEqualTo("PAID");
        JsonNode summary = parse(send("GET", "/me/summary", null, member1));
        assertThat(summary.path("totalOutstanding").asLong()).isZero();
        assertThat(summary.path("delinquent").asBoolean()).isFalse();

        Map<String, Object> payment = jdbc.sql("""
                SELECT fine_id, member_id, amount, actor FROM payments WHERE fine_id = :fineId
                """).param("fineId", UUID.fromString(fineId)).query().singleRow();
        assertThat(payment.get("member_id")).isEqualTo(MEMBER1_ID);
        assertThat(((Number) payment.get("amount")).longValue()).isEqualTo(15);
        assertThat(payment.get("actor")).isEqualTo("member1");

        HttpResponse<String> again = send("POST", "/" + fineId + "/pay", null, member1);
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(parse(again).path("detail").asText()).contains("already paid");
        Long paymentCount = jdbc.sql("SELECT count(*) FROM payments WHERE fine_id = :fineId")
                .param("fineId", UUID.fromString(fineId)).query(Long.class).single();
        assertThat(paymentCount).isEqualTo(1);

        GenericRecord paidEvent = awaitFineEvent(record -> {
            GenericRecord p = payload(record);
            return fineId.equals(text(p, "fineId")) && "fine.paid".equals(text(p, "eventType"));
        }, Duration.ofSeconds(20));
        assertThat(text(paidEvent, "actor")).isEqualTo("member1");
        assertThat(text(paidEvent, "correlationId")).isEqualTo(correlation);
        assertThat(text(paidEvent, "traceparent")).isEqualTo(TRACE);
        GenericRecord paidPayload = payload(paidEvent);
        assertThat(text(paidPayload, "eventType")).isEqualTo("fine.paid");
        assertThat(number(paidPayload, "amount")).isEqualTo(15);
        assertThat(number(paidPayload, "outstanding")).isZero();
        assertThat(text(paidPayload, "currency")).isEqualTo("INR");
        assertThat(((Number) paidPayload.get("days")).intValue()).isEqualTo(3);
        assertThat(text(paidPayload, "status")).isEqualTo("PAID");

        // Librarian can view all fines and record a payment for another member.
        UUID loan2 = UUID.randomUUID();
        publishBorrowed(loan2, MEMBER2_ID, UUID.randomUUID(), UUID.randomUUID(), dueAt);
        awaitTrackedLoan(loan2, Duration.ofSeconds(20));
        parse(send("POST", accrualPath(dueAt.plus(Duration.ofDays(1))), null, librarian));
        JsonNode allFines = parse(send("GET", "", null, librarian));
        String fine2Id = null;
        for (JsonNode item : allFines) {
            if (loan2.toString().equals(item.path("loanId").asText())) {
                fine2Id = item.path("id").asText();
            }
        }
        assertThat(fine2Id).isNotNull();
        assertThat(send("GET", "", null, member1).statusCode()).isEqualTo(403);
        HttpResponse<String> staffPay = send("POST", "/" + fine2Id + "/pay", null, librarian);
        assertThat(staffPay.statusCode()).as("body=%s", staffPay.body()).isEqualTo(200);
        assertThat(parse(staffPay).path("status").asText()).isEqualTo("PAID");
        assertThat(send("GET", "", null, admin).statusCode()).isEqualTo(200);
        Map<String, Object> staffPayment = jdbc.sql("""
                SELECT actor FROM payments WHERE fine_id = :fineId
                """).param("fineId", UUID.fromString(fine2Id)).query().singleRow();
        assertThat(staffPayment.get("actor")).isEqualTo("librarian1");
    }

    @Test
    void payWithIdempotencyKeyReplaysOriginalOutcomeWithoutDoublePayment() throws Exception {
        UUID loanId = UUID.randomUUID();
        Instant dueAt = Instant.parse("2026-01-01T00:00:00Z");
        publishBorrowed(loanId, MEMBER1_ID, UUID.randomUUID(), UUID.randomUUID(), dueAt);
        awaitTrackedLoan(loanId, Duration.ofSeconds(20));
        parse(send("POST", accrualPath(dueAt.plus(Duration.ofHours(60))), null,
                FinesTestTokens.librarianToken()));
        JsonNode fine = awaitFineForLoan(loanId, Duration.ofSeconds(20));
        String fineId = fine.path("id").asText();
        String member1 = FinesTestTokens.memberToken("member1");
        Map<String, String> headers = Map.of("Idempotency-Key", "pay-" + fineId);

        HttpResponse<String> first = send("POST", "/" + fineId + "/pay", null, member1, headers);
        assertThat(first.statusCode()).as("body=%s", first.body()).isEqualTo(200);
        JsonNode paid = parse(first);
        assertThat(paid.path("status").asText()).isEqualTo("PAID");

        HttpResponse<String> replay = send("POST", "/" + fineId + "/pay", null, member1, headers);
        assertThat(replay.statusCode()).as("body=%s", replay.body()).isEqualTo(200);
        JsonNode replayed = parse(replay);
        assertThat(replayed.path("id").asText()).isEqualTo(fineId);
        assertThat(replayed.path("status").asText()).isEqualTo("PAID");
        assertThat(replayed.path("paidAmount").asLong()).isEqualTo(15);
        assertThat(jdbc.sql("SELECT count(*) FROM payments WHERE fine_id = :fineId")
                .param("fineId", UUID.fromString(fineId)).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM outbox
                WHERE event_type = 'fine.paid' AND aggregate_id = :fineId
                """).param("fineId", UUID.fromString(fineId)).query(Long.class).single()).isEqualTo(1);

        assertThat(send("POST", "/" + fineId + "/pay", null, member1,
                Map.of("Idempotency-Key", " ")).statusCode()).isEqualTo(400);
        assertThat(send("POST", "/" + fineId + "/pay", null, member1,
                Map.of("Idempotency-Key", "k".repeat(129))).statusCode()).isEqualTo(400);

        HttpResponse<String> failed = send("POST", "/" + fineId + "/pay", null, member1,
                Map.of("Idempotency-Key", "failed-pay-key"));
        assertThat(failed.statusCode()).isEqualTo(409);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM idempotency_key WHERE actor = 'member1' AND idempotency_key = 'failed-pay-key'
                """).query(Long.class).single()).isZero();

        jdbc.sql("""
                INSERT INTO idempotency_key (command, actor, idempotency_key, response_status, response_body, created_at)
                VALUES (:command, 'member1', 'inflight-key', 0, '', NOW())
                """).param("command", "pay-fine:" + fineId).update();
        HttpResponse<String> inflight = send("POST", "/" + fineId + "/pay", null, member1,
                Map.of("Idempotency-Key", "inflight-key"));
        assertThat(inflight.statusCode()).isEqualTo(409);
        assertThat(parse(inflight).path("detail").asText()).contains("in progress");
    }

    @Test
    void poisonCirculationEventRetriesViaRetryTopicThenDlqWithoutBlockingHealthyEvents() throws Exception {
        UUID poisonLoan = UUID.randomUUID();
        String poisonEventId = UUID.randomUUID().toString();
        publishBorrowedWithoutDueAt(poisonEventId, poisonLoan, MEMBER1_ID, UUID.randomUUID(), UUID.randomUUID());

        UUID healthyLoan = UUID.randomUUID();
        String healthyEventId = UUID.randomUUID().toString();
        Instant dueAt = Instant.parse("2026-02-01T00:00:00Z");
        publishBorrowed(healthyEventId, healthyLoan, MEMBER2_ID, UUID.randomUUID(), UUID.randomUUID(), dueAt);

        awaitTrackedLoan(healthyLoan, Duration.ofSeconds(20));

        List<ConsumerRecord<String, byte[]>> retries = awaitTopicRecords("circulation.events.retry",
                records -> records.stream().filter(record -> matchesEvent(record, poisonEventId)).count() >= 2,
                Duration.ofSeconds(20));
        List<String> attempts = retries.stream()
                .filter(record -> matchesEvent(record, poisonEventId))
                .map(record -> header(record, "retry-attempt"))
                .toList();
        assertThat(attempts).containsExactlyInAnyOrder("1", "2");

        ConsumerRecord<String, byte[]> dlqRecord = awaitTopicRecords("circulation.events.dlq",
                records -> records.stream().anyMatch(record -> matchesEvent(record, poisonEventId)),
                Duration.ofSeconds(20)).stream()
                .filter(record -> matchesEvent(record, poisonEventId))
                .findFirst()
                .orElseThrow();
        assertThat(header(dlqRecord, "original-topic")).isEqualTo("circulation.events");
        assertThat(header(dlqRecord, "attempts")).isEqualTo("2");
        assertThat(header(dlqRecord, "max-retries")).isEqualTo("2");
        assertThat(header(dlqRecord, "poison")).isEqualTo("false");
        assertThat(header(dlqRecord, "error")).contains("dueAt");

        Long poisonTracked = jdbc.sql("SELECT count(*) FROM active_loan WHERE loan_id = :loanId")
                .param("loanId", poisonLoan).query(Long.class).single();
        assertThat(poisonTracked).isZero();

        publishRaw("circulation.events", new byte[]{1, 2, 3});
        ConsumerRecord<String, byte[]> poisonDlq = awaitTopicRecords("circulation.events.dlq",
                records -> records.stream().anyMatch(record -> java.util.Arrays.equals(
                        record.value(), new byte[]{1, 2, 3})),
                Duration.ofSeconds(20)).stream()
                .filter(record -> java.util.Arrays.equals(record.value(), new byte[]{1, 2, 3}))
                .findFirst()
                .orElseThrow();
        assertThat(header(poisonDlq, "poison")).isEqualTo("true");
        assertThat(header(poisonDlq, "attempts")).isEqualTo("0");
        assertThat(header(poisonDlq, "error")).contains("Avro");

        int inspected = DlqInspector.run(new String[]{
                "--bootstrap", bootstrapServers(),
                "--schema-registry", schemaRegistryUrl,
                "--topic", "circulation.events.dlq",
                "--count", "50",
                "--timeout-ms", "4000"
        });
        assertThat(inspected).isPositive();
        int replayed = DlqInspector.run(new String[]{
                "--bootstrap", bootstrapServers(),
                "--schema-registry", schemaRegistryUrl,
                "--topic", "circulation.events.dlq",
                "--target-topic", "fines.test.replay",
                "--count", "50",
                "--timeout-ms", "4000",
                "--replay"
        });
        assertThat(replayed).isPositive();

        String returnedEventId = UUID.randomUUID().toString();
        publishReturned(returnedEventId, healthyLoan, MEMBER2_ID, UUID.randomUUID(), UUID.randomUUID(),
                dueAt, dueAt.plus(Duration.ofDays(2)));
        awaitFineForLoan(healthyLoan, "member2", Duration.ofSeconds(20));
    }

    @Test
    void unpaidBalanceAboveThresholdMarksMemberDelinquentViaMembersAndPublishesEvents() throws Exception {
        UUID loanId = UUID.randomUUID();
        Instant dueAt = Instant.parse("2026-01-01T00:00:00Z");
        publishBorrowed(loanId, MEMBER1_ID, UUID.randomUUID(), UUID.randomUUID(), dueAt);
        awaitTrackedLoan(loanId, Duration.ofSeconds(20));
        String librarian = FinesTestTokens.librarianToken();

        // 40 days * ₹5 = ₹200 exactly: threshold is strictly exceeded, so not delinquent.
        JsonNode atThreshold = parse(send("POST", accrualPath(dueAt.plus(Duration.ofDays(40))), null, librarian));
        assertThat(atThreshold.path("finesAccrued").asInt()).isEqualTo(1);
        assertThat(atThreshold.path("totalAccrued").asLong()).isEqualTo(200);
        assertThat(atThreshold.path("delinquentMembers")).isEmpty();
        assertThat(DELINQUENT_CALLS.getOrDefault(MEMBER1_ID, new AtomicInteger()).get()).isZero();

        JsonNode summaryAtThreshold = parse(send("GET", "/me/summary", null,
                FinesTestTokens.memberToken("member1")));
        assertThat(summaryAtThreshold.path("totalOutstanding").asLong()).isEqualTo(200);
        assertThat(summaryAtThreshold.path("delinquent").asBoolean()).isFalse();

        // One more overdue day: ₹205 > ₹200 -> Members marked DELINQUENT and events published.
        JsonNode overThreshold = parse(send("POST", accrualPath(dueAt.plus(Duration.ofDays(41))), null, librarian));
        assertThat(overThreshold.path("finesAccrued").asInt()).isEqualTo(1);
        assertThat(overThreshold.path("totalAccrued").asLong()).isEqualTo(5);
        assertThat(overThreshold.path("delinquentMembers")).hasSize(1);
        assertThat(overThreshold.path("delinquentMembers").get(0).asText()).isEqualTo(MEMBER1_ID.toString());

        assertThat(MEMBER_STATUS.get(MEMBER1_ID)).isEqualTo("DELINQUENT");
        assertThat(DELINQUENT_CALLS.get(MEMBER1_ID).get()).isEqualTo(1);

        JsonNode me = parse(send("GET", "/me", null, FinesTestTokens.memberToken("member1")));
        String fineId = me.path("fines").get(0).path("id").asText();
        assertThat(me.path("totalOutstanding").asLong()).isEqualTo(205);
        assertThat(me.path("delinquent").asBoolean()).isTrue();

        GenericRecord delinquentEvent = awaitFineEvent(record -> {
            GenericRecord p = payload(record);
            return fineId.equals(text(p, "fineId")) && "fine.delinquent".equals(text(p, "eventType"));
        }, Duration.ofSeconds(20));
        assertThat(text(delinquentEvent, "actor")).isEqualTo("librarian1");
        GenericRecord delinquentPayload = payload(delinquentEvent);
        assertThat(text(delinquentPayload, "eventType")).isEqualTo("fine.delinquent");
        assertThat(text(delinquentPayload, "fineId")).isEqualTo(fineId);
        assertThat(text(delinquentPayload, "memberId")).isEqualTo(MEMBER1_ID.toString());
        assertThat(text(delinquentPayload, "loanId")).isEqualTo(loanId.toString());
        assertThat(number(delinquentPayload, "amount")).isEqualTo(205);
        assertThat(number(delinquentPayload, "outstanding")).isEqualTo(205);
        assertThat(text(delinquentPayload, "currency")).isEqualTo("INR");
        assertThat(((Number) delinquentPayload.get("days")).intValue()).isEqualTo(41);
        assertThat(text(delinquentPayload, "status")).isEqualTo("UNPAID");

        // Further accrual while already DELINQUENT does not emit a duplicate fine.delinquent.
        JsonNode nextDay = parse(send("POST", accrualPath(dueAt.plus(Duration.ofDays(42))), null, librarian));
        assertThat(nextDay.path("finesAccrued").asInt()).isEqualTo(1);
        assertThat(nextDay.path("delinquentMembers")).isEmpty();
        assertThat(DELINQUENT_CALLS.get(MEMBER1_ID).get()).isEqualTo(2);
        List<GenericRecord> delinquentEvents = collectFineEvents(record -> {
            GenericRecord p = payload(record);
            return fineId.equals(text(p, "fineId")) && "fine.delinquent".equals(text(p, "eventType"));
        }, 2, Duration.ofSeconds(2));
        assertThat(delinquentEvents).hasSize(1);

        // After a librarian reactivates the member, crossing the threshold again re-marks
        // DELINQUENT and emits a fresh fine.delinquent event (the marker is not permanent).
        MEMBER_STATUS.put(MEMBER1_ID, "ACTIVE");
        JsonNode reMarked = parse(send("POST", accrualPath(dueAt.plus(Duration.ofDays(43))), null, librarian));
        assertThat(reMarked.path("finesAccrued").asInt()).isEqualTo(1);
        assertThat(reMarked.path("delinquentMembers")).hasSize(1);
        assertThat(reMarked.path("delinquentMembers").get(0).asText()).isEqualTo(MEMBER1_ID.toString());
        assertThat(MEMBER_STATUS.get(MEMBER1_ID)).isEqualTo("DELINQUENT");
        assertThat(DELINQUENT_CALLS.get(MEMBER1_ID).get()).isEqualTo(3);
        List<GenericRecord> reMarkedEvents = collectFineEvents(record -> {
            GenericRecord p = payload(record);
            return fineId.equals(text(p, "fineId")) && "fine.delinquent".equals(text(p, "eventType"));
        }, 2, Duration.ofSeconds(20));
        assertThat(reMarkedEvents).hasSize(2);
    }

    @Test
    void delinquencyDefersForSuspendedMembersAndRetriesWhenMembersRecovers() throws Exception {
        Instant dueAt = Instant.parse("2026-01-01T00:00:00Z");
        UUID loan2 = UUID.randomUUID();
        publishBorrowed(loan2, MEMBER2_ID, UUID.randomUUID(), UUID.randomUUID(), dueAt);
        awaitTrackedLoan(loan2, Duration.ofSeconds(20));
        String librarian = FinesTestTokens.librarianToken();

        // Members unavailable: accrual still commits, no delinquency notice, no fine.delinquent.
        DELINQUENT_UNAVAILABLE.set(true);
        try {
            JsonNode run = parse(send("POST", accrualPath(dueAt.plus(Duration.ofDays(41))), null, librarian));
            assertThat(run.path("finesAccrued").asInt()).isEqualTo(1);
            assertThat(run.path("totalAccrued").asLong()).isEqualTo(205);
            assertThat(run.path("delinquentMembers")).isEmpty();
        } finally {
            DELINQUENT_UNAVAILABLE.set(false);
        }
        assertThat(MEMBER_STATUS.get(MEMBER2_ID)).isEqualTo("ACTIVE");

        // Suspended member cannot transition to DELINQUENT; notice is deferred, no event.
        MEMBER_STATUS.put(MEMBER2_ID, "SUSPENDED");
        JsonNode suspendedRun = parse(send("POST", accrualPath(dueAt.plus(Duration.ofDays(41))), null, librarian));
        assertThat(suspendedRun.path("finesAccrued").asInt()).isZero();
        assertThat(suspendedRun.path("delinquentMembers")).isEmpty();
        assertThat(MEMBER_STATUS.get(MEMBER2_ID)).isEqualTo("SUSPENDED");
        assertThat(DELINQUENT_CALLS.get(MEMBER2_ID).get()).isEqualTo(1);

        // Reactivated member: the next accrual retries the notice and emits fine.delinquent.
        MEMBER_STATUS.put(MEMBER2_ID, "ACTIVE");
        JsonNode retryRun = parse(send("POST", accrualPath(dueAt.plus(Duration.ofDays(41))), null, librarian));
        assertThat(retryRun.path("finesAccrued").asInt()).isZero();
        assertThat(retryRun.path("delinquentMembers")).hasSize(1);
        assertThat(retryRun.path("delinquentMembers").get(0).asText()).isEqualTo(MEMBER2_ID.toString());
        assertThat(MEMBER_STATUS.get(MEMBER2_ID)).isEqualTo("DELINQUENT");
        assertThat(DELINQUENT_CALLS.get(MEMBER2_ID).get()).isEqualTo(2);

        JsonNode me = parse(send("GET", "/me", null, FinesTestTokens.memberToken("member2")));
        String fineId = me.path("fines").get(0).path("id").asText();
        GenericRecord event = awaitFineEvent(record -> {
            GenericRecord p = payload(record);
            return fineId.equals(text(p, "fineId")) && "fine.delinquent".equals(text(p, "eventType"));
        }, Duration.ofSeconds(20));
        assertThat(number(payload(event), "outstanding")).isEqualTo(205);
    }

    @Test
    void authenticationRolesValidationAndOpenApi() throws Exception {
        String member = FinesTestTokens.memberToken("member1");
        String librarian = FinesTestTokens.librarianToken();
        String admin = FinesTestTokens.adminToken();

        assertThat(send("GET", "/me", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/me/summary", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "", null, null).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/accrual/run", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/me", null, "not-a-jwt").statusCode()).isEqualTo(401);
        assertThat(send("GET", "/me", null,
                FinesTestTokens.untrustedToken("member1", java.util.List.of("member"))).statusCode())
                .isEqualTo(401);
        assertThat(send("GET", "/me", null,
                FinesTestTokens.expiredToken("member1", java.util.List.of("member"))).statusCode())
                .isEqualTo(401);
        assertThat(send("GET", "/me", null, FinesTestTokens.tokenWithoutRealmAccess()).statusCode())
                .isEqualTo(403);
        assertThat(send("GET", "/me", null, FinesTestTokens.memberToken("ghost")).statusCode())
                .isEqualTo(404);
        assertThat(send("GET", "/me", null, librarian).statusCode()).isEqualTo(404);

        assertThat(send("GET", "", null, member).statusCode()).isEqualTo(403);
        assertThat(send("POST", "/accrual/run", null, member).statusCode()).isEqualTo(403);
        assertThat(send("GET", "", null, librarian).statusCode()).isEqualTo(200);
        assertThat(send("GET", "", null, admin).statusCode()).isEqualTo(200);

        HttpResponse<String> badAsOf = send("POST", "/accrual/run?asOf=not-a-timestamp", null, librarian);
        assertThat(badAsOf.statusCode()).isEqualTo(400);
        assertThat(parse(badAsOf).path("detail").asText()).contains("Invalid asOf timestamp");

        Instant before = Instant.now().minusSeconds(5);
        HttpResponse<String> nowRun = send("POST", "/accrual/run", null, librarian);
        assertThat(nowRun.statusCode()).isEqualTo(200);
        Instant asOf = Instant.parse(parse(nowRun).path("asOf").asText());
        assertThat(asOf).isBetween(before, Instant.now().plus(Duration.ofSeconds(5)));
        assertThat(parse(nowRun).path("loansProcessed").asInt()).isZero();

        MEMBERS_UNAVAILABLE.set(true);
        try {
            HttpResponse<String> down = send("GET", "/me", null, member);
            assertThat(down.statusCode()).isEqualTo(503);
            assertThat(parse(down).path("detail").asText()).contains("Members service is unavailable");
            HttpResponse<String> downSummary = send("GET", "/me/summary", null, member);
            assertThat(downSummary.statusCode()).isEqualTo(503);
        } finally {
            MEMBERS_UNAVAILABLE.set(false);
        }

        HttpResponse<String> docs = send("GET", "/v3/api-docs", null, null);
        assertThat(docs.statusCode()).isEqualTo(200);
        JsonNode doc = parse(docs);
        assertThat(doc.path("openapi").asText()).startsWith("3.1");
        assertThat(doc.path("paths").has("/me")).isTrue();
        assertThat(doc.path("paths").has("/me/summary")).isTrue();
        assertThat(doc.path("paths").has("/")).isTrue();
        assertThat(doc.path("paths").has("/{id}")).isTrue();
        assertThat(doc.path("paths").has("/{id}/pay")).isTrue();
        assertThat(doc.path("paths").has("/accrual/run")).isTrue();
        assertThat(doc.path("info").path("description").asText())
                .contains("₹5", "₹200", "UNPAID", "PAID", "INR");
    }

    @Test
    void schemaRegistryEnforcesBackwardCompatibilityAndVerifierDecodesFineEvents() throws Exception {
        UUID loanId = UUID.randomUUID();
        Instant dueAt = Instant.parse("2026-01-01T00:00:00Z");
        publishBorrowed(loanId, MEMBER1_ID, UUID.randomUUID(), UUID.randomUUID(), dueAt);
        awaitTrackedLoan(loanId, Duration.ofSeconds(20));
        parse(send("POST", accrualPath(dueAt.plus(Duration.ofDays(2))), null,
                FinesTestTokens.librarianToken()));
        awaitFineForLoan(loanId, Duration.ofSeconds(20));
        awaitFineEvent(record -> "fine.accrued".equals(text(payload(record), "eventType")),
                Duration.ofSeconds(20));

        awaitSchemaRegistry();
        SchemaRegistryClient client = new SchemaRegistryClient(schemaRegistryUrl, json);
        int registeredId = client.register("fines.events-value", fineEventSchema.schemaJson());
        assertThat(registeredId).isPositive();
        assertThat(client.compatibility("fines.events-value")).isEqualTo("BACKWARD");
        assertThat(client.isCompatible("fines.events-value", fineEventSchema.schemaJson())).isTrue();
        assertThat(client.fetchSchema(registeredId).toString()).isEqualTo(fineEventSchema.schema().toString());

        ObjectNode schemaNode = (ObjectNode) json.readTree(fineEventSchema.schemaJson());
        ArrayNode fields = (ArrayNode) schemaNode.get("fields");
        fields.add(json.createObjectNode().put("name", "breakingRequiredField").put("type", "string"));
        String incompatible = json.writeValueAsString(schemaNode);
        assertThat(client.isCompatible("fines.events-value", incompatible)).isFalse();
        SchemaRegistryClient rejecting = new SchemaRegistryClient(schemaRegistryUrl, json);
        assertThatThrownBy(() -> rejecting.register("fines.events-value", incompatible))
                .isInstanceOf(EventBackendException.class)
                .hasMessageContaining("rejected");

        int printed = FinesEventVerifier.run(new String[]{
                "--bootstrap", bootstrapServers(),
                "--schema-registry", schemaRegistryUrl,
                "--topic", "fines.events",
                "--count", "1",
                "--timeout-ms", "20000"
        });
        assertThat(printed).isEqualTo(1);
    }
}
