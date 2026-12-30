package com.microdemo.notifications;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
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

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NotificationsApiIntegrationTest {

    private static final UUID MEMBER1_ID = UUID.fromString("11111111-aaaa-4111-8111-111111111111");
    private static final UUID MEMBER2_ID = UUID.fromString("22222222-bbbb-4222-8222-222222222222");
    private static final Map<String, UUID> USERNAMES = Map.of(
            "member1", MEMBER1_ID,
            "member2", MEMBER2_ID);
    private static final Map<UUID, String> USERNAME_BY_ID = Map.of(
            MEMBER1_ID, "member1",
            MEMBER2_ID, "member2");
    private static final Set<UUID> CONTACT_FAILURES = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean MEMBERS_UNAVAILABLE = new AtomicBoolean();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpServer STUB_HTTP = startStubHttpServer();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16.16-alpine")
            .withDatabaseName("notifications")
            .withUsername("notifications")
            .withPassword("notifications");

    @Container
    static final RedpandaContainer REDPANDA = new RedpandaContainer(
            DockerImageName.parse("docker.io/redpandadata/redpanda:v25.3.18")
                    .asCompatibleSubstituteFor("docker.redpanda.com/redpandadata/redpanda"));

    @Container
    static final GenericContainer<?> MAILPIT = new GenericContainer<>(
            DockerImageName.parse("docker.io/axllent/mailpit:v1.35.1"))
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/api/v1/info").forPort(8025).forStatusCode(200))
            .withStartupTimeout(Duration.ofSeconds(120));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", NotificationsTestTokens::jwksUri);
        registry.add("notifications.members.base-url",
                () -> "http://127.0.0.1:" + STUB_HTTP.getAddress().getPort() + "/api/members");
        registry.add("notifications.events.kafka-bootstrap-servers", NotificationsApiIntegrationTest::bootstrapServers);
        registry.add("notifications.events.schema-registry-url", REDPANDA::getSchemaRegistryAddress);
        registry.add("notifications.events.poll-interval-ms", () -> "100");
        registry.add("spring.mail.host", MAILPIT::getHost);
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        registry.add("spring.mail.properties.mail.smtp.connectiontimeout", () -> "2000");
        registry.add("spring.mail.properties.mail.smtp.timeout", () -> "2000");
        registry.add("spring.mail.properties.mail.smtp.writetimeout", () -> "2000");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();
    private final NotificationTestEvents events;
    private final String member1Token = NotificationsTestTokens.memberToken("member1");
    private final String member2Token = NotificationsTestTokens.memberToken("member2");

    NotificationsApiIntegrationTest() {
        this.events = new NotificationTestEvents(bootstrapServers(), REDPANDA.getSchemaRegistryAddress());
    }

    @AfterAll
    static void stopStub() {
        STUB_HTTP.stop(0);
    }

    @BeforeEach
    void reset() throws Exception {
        jdbc.sql("TRUNCATE TABLE notifications, processed_event").update();
        CONTACT_FAILURES.clear();
        MEMBERS_UNAVAILABLE.set(false);
        deleteMailpitMessages();
    }

    private static String bootstrapServers() {
        return REDPANDA.getBootstrapServers().replace("PLAINTEXT://", "");
    }

    private static HttpServer startStubHttpServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", NotificationsApiIntegrationTest::handleStub);
            server.start();
            return server;
        } catch (IOException error) {
            throw new IllegalStateException("Unable to start test stub HTTP server", error);
        }
    }

    private static void handleStub(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            if (MEMBERS_UNAVAILABLE.get()) {
                respond(exchange, 503, "{\"detail\":\"members unavailable\"}");
                return;
            }
            if (path.startsWith("/api/members/internal/by-username/")
                    && "GET".equals(exchange.getRequestMethod())) {
                String username = URLDecoder.decode(
                        path.substring("/api/members/internal/by-username/".length()),
                        StandardCharsets.UTF_8);
                UUID id = USERNAMES.get(username);
                if (id == null) {
                    respond(exchange, 404, "{\"detail\":\"no member profile\"}");
                    return;
                }
                respond(exchange, 200, JSON.writeValueAsString(Map.of(
                        "id", id.toString(), "username", username, "status", "ACTIVE")));
                return;
            }
            if (path.startsWith("/api/members/internal/") && path.endsWith("/contact")
                    && "GET".equals(exchange.getRequestMethod())) {
                String segment = path.substring("/api/members/internal/".length(), path.length() - "/contact".length());
                UUID id;
                try {
                    id = UUID.fromString(segment);
                } catch (IllegalArgumentException error) {
                    respond(exchange, 400, "{\"detail\":\"bad id\"}");
                    return;
                }
                String username = USERNAME_BY_ID.get(id);
                if (username == null) {
                    respond(exchange, 404, "{\"detail\":\"member not found\"}");
                    return;
                }
                if (CONTACT_FAILURES.contains(id)) {
                    respond(exchange, 503, "{\"detail\":\"vault unavailable\"}");
                    return;
                }
                respond(exchange, 200, JSON.writeValueAsString(Map.of(
                        "id", id.toString(),
                        "username", username,
                        "email", username + "@library.test")));
                return;
            }
            respond(exchange, 404, "{\"detail\":\"not found\"}");
        } catch (RuntimeException error) {
            respond(exchange, 500, "{\"detail\":\"stub error\"}");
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

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + "/api/notifications" + path);
    }

    private HttpResponse<String> send(String method, String path, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path));
        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode parse(HttpResponse<String> response) throws Exception {
        return json.readTree(response.body());
    }

    private JsonNode awaitNotification(String username, String token, String sourceEventId, Duration timeout)
            throws Exception {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> response = send("GET", "/me", token);
            if (response.statusCode() == 200) {
                JsonNode body = parse(response);
                for (JsonNode notification : body.path("notifications")) {
                    if (sourceEventId.equals(notification.path("sourceEventId").asText())) {
                        return notification;
                    }
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Notification for event " + sourceEventId + " was not observed within " + timeout);
    }

    private JsonNode awaitEmailSent(String username, String token, String sourceEventId) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> response = send("GET", "/me", token);
            if (response.statusCode() == 200) {
                JsonNode body = parse(response);
                for (JsonNode notification : body.path("notifications")) {
                    if (sourceEventId.equals(notification.path("sourceEventId").asText())
                            && !"PENDING".equals(notification.path("emailStatus").asText())) {
                        return notification;
                    }
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Email status for event " + sourceEventId + " did not settle");
    }

    private void await(String what, Duration timeout, Check check) throws Exception {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            if (check.test()) {
                return;
            }
            Thread.sleep(150);
        }
        throw new AssertionError("Timed out waiting for " + what);
    }

    @FunctionalInterface
    private interface Check {
        boolean test() throws Exception;
    }

    private String mailpitBase() {
        return "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025);
    }

    private void deleteMailpitMessages() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(mailpitBase() + "/api/v1/messages"))
                .DELETE()
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("delete mailpit: %s", response.body()).isIn(200, 204);
    }

    private List<JsonNode> mailpitMessages() throws Exception {
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(mailpitBase() + "/api/v1/messages?limit=1000"))
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("mailpit list: %s", response.body()).isEqualTo(200);
        JsonNode body = json.readTree(response.body());
        List<JsonNode> messages = new ArrayList<>();
        for (JsonNode message : body.path("messages")) {
            messages.add(message);
        }
        return messages;
    }

    private JsonNode mailpitMessageDetail(String id) throws Exception {
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(mailpitBase() + "/api/v1/message/" + id))
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("mailpit detail: %s", response.body()).isEqualTo(200);
        return json.readTree(response.body());
    }

    private static String field(JsonNode node, String... names) {
        for (String name : names) {
            if (node.hasNonNull(name)) {
                return node.get(name).asText();
            }
        }
        return null;
    }

    private static List<String> recipients(JsonNode message) {
        JsonNode to = message.has("To") ? message.get("To") : message.get("to");
        List<String> addresses = new ArrayList<>();
        if (to != null && to.isArray()) {
            for (JsonNode entry : to) {
                String address = field(entry, "Address", "address");
                if (address != null) {
                    addresses.add(address);
                }
            }
        }
        return addresses;
    }

    private static String messageText(JsonNode detail) {
        String text = field(detail, "Text", "text");
        if (text == null) {
            text = field(detail, "HTML", "html");
        }
        return text == null ? "" : text;
    }

    @Test
    void fineAccruedEventCreatesInboxEntryAndSendsEmailThroughMailpit() throws Exception {
        UUID fineId = UUID.randomUUID();
        UUID loanId = UUID.randomUUID();
        UUID bookId = UUID.randomUUID();
        UUID copyId = UUID.randomUUID();
        String eventId = UUID.randomUUID().toString();

        events.publishFineEvent(eventId, "fine.accrued", MEMBER1_ID, fineId, loanId, bookId, copyId,
                15L, 15L, 3, "UNPAID");

        JsonNode notification = awaitEmailSent("member1", member1Token, eventId);
        assertThat(notification.path("memberId").asText()).isEqualTo(MEMBER1_ID.toString());
        assertThat(notification.path("eventType").asText()).isEqualTo("fine.accrued");
        assertThat(notification.path("title").asText()).isEqualTo("Overdue fine accrued");
        assertThat(notification.path("body").asText())
                .contains("₹15")
                .contains(loanId.toString().substring(0, 8))
                .contains(bookId.toString().substring(0, 8))
                .contains("3 overdue days")
                .contains("Outstanding balance: ₹15");
        assertThat(notification.path("emailStatus").asText()).isEqualTo("SENT");
        assertThat(notification.path("emailAttempts").asInt()).isEqualTo(1);
        assertThat(notification.path("unread").asBoolean()).isTrue();
        assertThat(notification.path("createdAt").asText()).isNotBlank();

        HttpResponse<String> me = send("GET", "/me", member1Token);
        assertThat(me.statusCode()).isEqualTo(200);
        JsonNode meBody = parse(me);
        assertThat(meBody.path("memberId").asText()).isEqualTo(MEMBER1_ID.toString());
        assertThat(meBody.path("username").asText()).isEqualTo("member1");
        assertThat(meBody.path("unreadCount").asInt()).isEqualTo(1);
        assertThat(meBody.path("notifications")).hasSize(1);

        await("Mailpit received the email", Duration.ofSeconds(10), () -> mailpitMessages().size() == 1);
        JsonNode message = mailpitMessages().get(0);
        assertThat(field(message, "Subject", "subject")).isEqualTo("Overdue fine accrued");
        assertThat(recipients(message)).containsExactly("member1@library.test");
        String id = field(message, "ID", "id");
        assertThat(id).isNotBlank();
        String text = messageText(mailpitMessageDetail(id));
        assertThat(text)
                .contains("₹15")
                .contains(loanId.toString().substring(0, 8))
                .contains("Outstanding balance: ₹15");
    }

    @Test
    void finePaidDelinquentAndCirculationEventsCreateInboxEntriesAndEmails() throws Exception {
        UUID fineId = UUID.randomUUID();
        UUID loan1 = UUID.randomUUID();
        UUID book1 = UUID.randomUUID();
        UUID loan2 = UUID.randomUUID();
        UUID book2 = UUID.randomUUID();
        String paidEvent = UUID.randomUUID().toString();
        String delinquentEvent = UUID.randomUUID().toString();
        String borrowedEvent = UUID.randomUUID().toString();
        String returnedEvent = UUID.randomUUID().toString();

        events.publishFineEvent(paidEvent, "fine.paid", MEMBER1_ID, fineId, loan1, book1, UUID.randomUUID(),
                15L, 0L, 3, "PAID");
        events.publishFineEvent(delinquentEvent, "fine.delinquent", MEMBER1_ID, fineId, loan1, book1,
                UUID.randomUUID(), 205L, 205L, 41, "UNPAID");
        events.publishCirculationEvent(borrowedEvent, "loan.borrowed", MEMBER1_ID, loan2, book2,
                UUID.randomUUID(), "2026-03-01T00:00:00Z", null, "ACTIVE");
        events.publishCirculationEvent(returnedEvent, "loan.returned", MEMBER1_ID, loan2, book2,
                UUID.randomUUID(), "2026-03-01T00:00:00Z", "2026-03-04T12:00:00Z", "RETURNED");

        JsonNode paid = awaitEmailSent("member1", member1Token, paidEvent);
        assertThat(paid.path("title").asText()).isEqualTo("Payment received");
        assertThat(paid.path("body").asText()).contains("₹15").contains(fineId.toString().substring(0, 8));

        JsonNode delinquent = awaitEmailSent("member1", member1Token, delinquentEvent);
        assertThat(delinquent.path("title").asText()).isEqualTo("Account marked delinquent");
        assertThat(delinquent.path("body").asText()).contains("₹205");

        JsonNode borrowed = awaitEmailSent("member1", member1Token, borrowedEvent);
        assertThat(borrowed.path("title").asText()).isEqualTo("Book borrowed");
        assertThat(borrowed.path("body").asText()).contains("2026-03-01T00:00:00Z");

        JsonNode returned = awaitEmailSent("member1", member1Token, returnedEvent);
        assertThat(returned.path("title").asText()).isEqualTo("Book returned");
        assertThat(returned.path("body").asText()).contains("2026-03-04T12:00:00Z");

        JsonNode me = parse(send("GET", "/me", member1Token));
        assertThat(me.path("notifications")).hasSize(4);
        assertThat(me.path("unreadCount").asInt()).isEqualTo(4);

        await("Mailpit received all four emails", Duration.ofSeconds(10), () -> mailpitMessages().size() == 4);
        List<String> subjects = new ArrayList<>();
        for (JsonNode message : mailpitMessages()) {
            assertThat(recipients(message)).containsExactly("member1@library.test");
            subjects.add(field(message, "Subject", "subject"));
        }
        assertThat(subjects).containsExactlyInAnyOrder(
                "Payment received", "Account marked delinquent", "Book borrowed", "Book returned");
    }

    @Test
    void holdReadyAndExpiredEventsCreateInboxEntriesAndEmails() throws Exception {
        UUID readyHoldId = UUID.randomUUID();
        UUID expiredHoldId = UUID.randomUUID();
        UUID bookId = UUID.randomUUID();
        String readyEvent = UUID.randomUUID().toString();
        String expiredEvent = UUID.randomUUID().toString();
        String deadline = "2026-04-03T12:00:00Z";

        events.publishHoldEvent(readyEvent, "hold.ready", MEMBER1_ID, readyHoldId, bookId,
                UUID.randomUUID(), deadline, "READY");
        events.publishHoldEvent(expiredEvent, "hold.expired", MEMBER1_ID, expiredHoldId, bookId,
                UUID.randomUUID(), deadline, "EXPIRED");

        JsonNode ready = awaitEmailSent("member1", member1Token, readyEvent);
        assertThat(ready.path("eventType").asText()).isEqualTo("hold.ready");
        assertThat(ready.path("title").asText()).isEqualTo("Hold ready for pickup");
        assertThat(ready.path("body").asText())
                .contains(readyHoldId.toString().substring(0, 8))
                .contains(bookId.toString().substring(0, 8))
                .contains(deadline);
        assertThat(ready.path("emailStatus").asText()).isEqualTo("SENT");

        JsonNode expired = awaitEmailSent("member1", member1Token, expiredEvent);
        assertThat(expired.path("eventType").asText()).isEqualTo("hold.expired");
        assertThat(expired.path("title").asText()).isEqualTo("Hold expired");
        assertThat(expired.path("body").asText())
                .contains(expiredHoldId.toString().substring(0, 8))
                .contains("next member");

        await("Mailpit received both hold emails", Duration.ofSeconds(10), () -> mailpitMessages().size() == 2);
        List<String> subjects = new ArrayList<>();
        for (JsonNode message : mailpitMessages()) {
            assertThat(recipients(message)).containsExactly("member1@library.test");
            subjects.add(field(message, "Subject", "subject"));
        }
        assertThat(subjects).containsExactlyInAnyOrder("Hold ready for pickup", "Hold expired");
    }

    @Test
    void duplicateDeliveryCreatesExactlyOneInboxEntryAndOneEmail() throws Exception {
        UUID fineId = UUID.randomUUID();
        UUID loanId = UUID.randomUUID();
        UUID bookId = UUID.randomUUID();
        String eventId = UUID.randomUUID().toString();

        events.publishFineEvent(eventId, "fine.accrued", MEMBER1_ID, fineId, loanId, bookId,
                UUID.randomUUID(), 25L, 25L, 5, "UNPAID");
        events.publishFineEvent(eventId, "fine.accrued", MEMBER1_ID, fineId, loanId, bookId,
                UUID.randomUUID(), 25L, 25L, 5, "UNPAID");

        awaitEmailSent("member1", member1Token, eventId);
        await("Mailpit received the first email", Duration.ofSeconds(10), () -> mailpitMessages().size() == 1);
        Thread.sleep(800);

        Long inboxRows = jdbc.sql("SELECT count(*) FROM notifications WHERE source_event_id = :sourceEventId")
                .param("sourceEventId", eventId)
                .query(Long.class).single();
        assertThat(inboxRows).isEqualTo(1);
        Long processed = jdbc.sql("SELECT count(*) FROM processed_event WHERE event_id = :eventId")
                .param("eventId", eventId)
                .query(Long.class).single();
        assertThat(processed).isEqualTo(1);
        JsonNode me = parse(send("GET", "/me", member1Token));
        assertThat(me.path("notifications")).hasSize(1);
        assertThat(mailpitMessages()).hasSize(1);
    }

    @Test
    void emailFailureIsRecordedWithoutLosingTheInboxEntry() throws Exception {
        CONTACT_FAILURES.add(MEMBER2_ID);
        UUID fineId = UUID.randomUUID();
        UUID loanId = UUID.randomUUID();
        UUID bookId = UUID.randomUUID();
        String eventId = UUID.randomUUID().toString();

        events.publishFineEvent(eventId, "fine.accrued", MEMBER2_ID, fineId, loanId, bookId,
                UUID.randomUUID(), 10L, 10L, 2, "UNPAID");

        JsonNode notification = awaitNotification("member2", member2Token, eventId, Duration.ofSeconds(20));
        assertThat(notification.path("title").asText()).isEqualTo("Overdue fine accrued");
        assertThat(notification.path("emailStatus").asText()).isEqualTo("FAILED");
        assertThat(notification.path("emailAttempts").asInt()).isZero();

        Map<String, Object> row = jdbc.sql("""
                        SELECT email_status, email_attempts, email_error FROM notifications
                        WHERE source_event_id = :sourceEventId
                        """)
                .param("sourceEventId", eventId).query().singleRow();
        assertThat(row.get("email_status")).isEqualTo("FAILED");
        assertThat(((Number) row.get("email_attempts")).intValue()).isZero();
        assertThat(String.valueOf(row.get("email_error"))).contains("contact lookup failed");

        Thread.sleep(500);
        assertThat(mailpitMessages()).isEmpty();
        JsonNode me = parse(send("GET", "/me", member2Token));
        assertThat(me.path("notifications")).hasSize(1);
    }

    @Test
    void ignoresUnmappedEventsAndSkipsUndecodableRecordsWithoutStoppingConsumers() throws Exception {
        String ignoredEvent = UUID.randomUUID().toString();
        String validEvent = UUID.randomUUID().toString();
        UUID loanId = UUID.randomUUID();
        UUID bookId = UUID.randomUUID();

        events.publishRaw("fines.events", new byte[]{1, 2, 3});
        events.publishFineEvent(ignoredEvent, "fine.accrued", null, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), 5L, 5L, 1, "UNPAID");
        events.publishCirculationEvent(validEvent, "loan.returned", MEMBER1_ID, loanId, bookId,
                UUID.randomUUID(), null, Instant.now().toString(), "RETURNED");

        JsonNode notification = awaitEmailSent("member1", member1Token, validEvent);
        assertThat(notification.path("eventType").asText()).isEqualTo("loan.returned");
        Thread.sleep(400);

        Long ignoredRows = jdbc.sql("SELECT count(*) FROM notifications WHERE source_event_id = :sourceEventId")
                .param("sourceEventId", ignoredEvent)
                .query(Long.class).single();
        assertThat(ignoredRows).isZero();
        Long validRows = jdbc.sql("SELECT count(*) FROM notifications WHERE source_event_id = :sourceEventId")
                .param("sourceEventId", validEvent)
                .query(Long.class).single();
        assertThat(validRows).isEqualTo(1);
    }

    @Test
    void apiRequiresAuthEnforcesOwnershipMarksReadAndPublishesOpenApi31() throws Exception {
        String eventId = UUID.randomUUID().toString();
        UUID fineId = UUID.randomUUID();
        events.publishFineEvent(eventId, "fine.paid", MEMBER1_ID, fineId, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), 15L, 0L, 3, "PAID");
        JsonNode notification = awaitEmailSent("member1", member1Token, eventId);
        String notificationId = notification.path("id").asText();

        // Authentication and role checks.
        assertThat(send("GET", "/me", null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/me", NotificationsTestTokens.untrustedToken("member1", List.of("member")))
                .statusCode()).isEqualTo(401);
        assertThat(send("GET", "/me", NotificationsTestTokens.expiredToken("member1", List.of("member")))
                .statusCode()).isEqualTo(401);
        assertThat(send("GET", "/me", NotificationsTestTokens.tokenWithoutRealmAccess()).statusCode())
                .isEqualTo(403);
        assertThat(send("POST", "/" + notificationId + "/read", null).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/me/read-all", null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/me", NotificationsTestTokens.memberToken("ghost")).statusCode())
                .isEqualTo(404);

        MEMBERS_UNAVAILABLE.set(true);
        HttpResponse<String> unavailable = send("GET", "/me", member1Token);
        assertThat(unavailable.statusCode()).isEqualTo(503);
        assertThat(parse(unavailable).path("detail").asText()).contains("Members");
        MEMBERS_UNAVAILABLE.set(false);

        // Ownership: another member cannot mark this notification read; staff can.
        assertThat(send("POST", "/" + notificationId + "/read", member2Token).statusCode()).isEqualTo(403);
        HttpResponse<String> read = send("POST", "/" + notificationId + "/read", member1Token);
        assertThat(read.statusCode()).as("body=%s", read.body()).isEqualTo(200);
        JsonNode readBody = parse(read);
        assertThat(readBody.path("unread").asBoolean()).isFalse();
        String readAt = readBody.path("readAt").asText();
        assertThat(readAt).isNotBlank();
        HttpResponse<String> readAgain = send("POST", "/" + notificationId + "/read", member1Token);
        assertThat(readAgain.statusCode()).isEqualTo(200);
        assertThat(parse(readAgain).path("readAt").asText()).isEqualTo(readAt);
        assertThat(send("POST", "/" + UUID.randomUUID() + "/read", member1Token).statusCode()).isEqualTo(404);

        // A second notification stays unread until read-all; library staff may also mark it read.
        String eventId2 = UUID.randomUUID().toString();
        events.publishFineEvent(eventId2, "fine.accrued", MEMBER1_ID, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), 5L, 5L, 1, "UNPAID");
        awaitEmailSent("member1", member1Token, eventId2);
        HttpResponse<String> staffRead = send("POST", "/" + notificationId + "/read",
                NotificationsTestTokens.librarianToken());
        assertThat(staffRead.statusCode()).isEqualTo(200);

        HttpResponse<String> readAll = send("POST", "/me/read-all", member1Token);
        assertThat(readAll.statusCode()).isEqualTo(200);
        assertThat(parse(readAll).path("updated").asLong()).isEqualTo(1);
        JsonNode me = parse(send("GET", "/me", member1Token));
        assertThat(me.path("unreadCount").asInt()).isZero();
        for (JsonNode item : me.path("notifications")) {
            assertThat(item.path("unread").asBoolean()).isFalse();
        }
        HttpResponse<String> readAllAgain = send("POST", "/me/read-all", member1Token);
        assertThat(parse(readAllAgain).path("updated").asLong()).isZero();

        // OpenAPI 3.1 documentation.
        HttpResponse<String> docs = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/notifications/v3/api-docs"))
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(docs.statusCode()).isEqualTo(200);
        JsonNode openApi = parse(docs);
        assertThat(openApi.path("openapi").asText()).startsWith("3.1");
        assertThat(openApi.path("paths").has("/me")).isTrue();
        assertThat(openApi.path("paths").has("/me/read-all")).isTrue();
        assertThat(openApi.path("paths").has("/{id}/read")).isTrue();
        assertThat(openApi.path("components").path("securitySchemes").has("bearerAuth")).isTrue();
    }
}
