package com.microdemo.members;

import com.microdemo.members.events.MemberEventSchema;
import com.microdemo.members.events.SchemaRegistryClient;
import com.microdemo.members.tools.MembersEventVerifier;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class MembersApiIntegrationTest {

    private static final String VAULT_ROOT_TOKEN = "members-test-root-token";
    private static final String VAULT_KEY = "members-pii";
    private static final String MEMBERS_TOKEN = MembersTestTokens.memberToken();
    private static final String LIBRARIAN_TOKEN = MembersTestTokens.librarianToken();
    private static final String ADMIN_TOKEN = MembersTestTokens.adminToken();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16.16-alpine")
            .withDatabaseName("members")
            .withUsername("members")
            .withPassword("members");

    @Container
    static final RedpandaContainer REDPANDA = new RedpandaContainer(
            DockerImageName.parse("docker.io/redpandadata/redpanda:v25.3.18")
                    .asCompatibleSubstituteFor("docker.redpanda.com/redpandadata/redpanda"));

    @Container
    static final GenericContainer<?> VAULT = new GenericContainer<>(
            DockerImageName.parse("docker.io/hashicorp/vault:1.21.4"))
            .withExposedPorts(8200)
            .withEnv("VAULT_DEV_ROOT_TOKEN_ID", VAULT_ROOT_TOKEN)
            .withCommand("server", "-dev", "-dev-listen-address=0.0.0.0:8200")
            .waitingFor(Wait.forHttp("/v1/sys/health").forPort(8200).forStatusCode(200))
            .withStartupTimeout(Duration.ofSeconds(120));

    private static volatile String scopedVaultToken;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", MembersTestTokens::jwksUri);
        registry.add("members.vault.url", MembersApiIntegrationTest::vaultBaseUrl);
        registry.add("members.vault.token", MembersApiIntegrationTest::scopedVaultToken);
        registry.add("members.events.kafka-bootstrap-servers", MembersApiIntegrationTest::bootstrapServers);
        registry.add("members.events.schema-registry-url", REDPANDA::getSchemaRegistryAddress);
        registry.add("members.outbox.poll-interval-ms", () -> "200");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MemberEventSchema eventSchema;

    @Value("${members.events.schema-registry-url}")
    String schemaRegistryUrl;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    @AfterAll
    static void restoreVaultKeyVersion() throws Exception {
        // Defensive: leave the Transit key able to decrypt older versions for any later suite.
        if (VAULT.isRunning()) {
            vaultRoot("POST", "/v1/transit/keys/" + VAULT_KEY + "/config",
                    Map.of("min_decryption_version", 1, "min_encryption_version", 0));
        }
    }

    private static String bootstrapServers() {
        return REDPANDA.getBootstrapServers().replace("PLAINTEXT://", "");
    }

    private static String vaultBaseUrl() {
        return "http://" + VAULT.getHost() + ":" + VAULT.getMappedPort(8200);
    }

    private static synchronized String scopedVaultToken() {
        if (scopedVaultToken != null) {
            return scopedVaultToken;
        }
        String base = vaultBaseUrl();
        String root = VAULT_ROOT_TOKEN;
        seedVault(base, root);
        scopedVaultToken = createScopedToken(base, root);
        return scopedVaultToken;
    }

    private static void seedVault(String base, String root) {
        awaitVault(base);
        try {
            HttpResponse<String> mount = vaultHttp(base, root, "POST", "/v1/sys/mounts/transit",
                    Map.of("type", "transit"));
            assertThat(mount.statusCode()).isIn(200, 204, 400);
            HttpResponse<String> key = vaultHttp(base, root, "POST", "/v1/transit/keys/" + VAULT_KEY, Map.of());
            assertThat(key.statusCode()).isIn(200, 204, 400);
            HttpResponse<String> policy = vaultHttp(base, root, "PUT", "/v1/sys/policies/acl/members-pii",
                    Map.of("policy", """
                            path "transit/encrypt/members-pii" {
                              capabilities = ["update"]
                            }
                            path "transit/decrypt/members-pii" {
                              capabilities = ["update"]
                            }
                            """));
            assertThat(policy.statusCode()).isIn(200, 204);
        } catch (Exception error) {
            throw new IllegalStateException("Unable to seed Vault Transit for tests", error);
        }
    }

    private static String createScopedToken(String base, String root) {
        try {
            HttpResponse<String> response = vaultHttp(base, root, "POST", "/v1/auth/token/create",
                    Map.of("policies", List.of("members-pii"), "ttl", "1h"));
            assertThat(response.statusCode()).isEqualTo(200);
            JsonNode body = new ObjectMapper().readTree(response.body());
            String token = body.path("auth").path("client_token").asText();
            assertThat(token).isNotBlank();
            return token;
        } catch (Exception error) {
            throw new IllegalStateException("Unable to create scoped Vault token", error);
        }
    }

    private static void awaitVault(String base) {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpResponse<String> response = HttpClient.newHttpClient().send(
                        HttpRequest.newBuilder(URI.create(base + "/v1/sys/health")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    return;
                }
            } catch (Exception ignored) {
                // Vault dev server is still starting.
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted waiting for Vault", error);
            }
        }
        throw new IllegalStateException("Vault did not become healthy at " + base);
    }

    private static HttpResponse<String> vaultHttp(String base, String token, String method, String path,
                                                  Object body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base + path))
                .header("X-Vault-Token", token)
                .header("Content-Type", "application/json");
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            byte[] payload = new ObjectMapper().writeValueAsString(body).getBytes();
            builder.method(method, HttpRequest.BodyPublishers.ofByteArray(payload));
        }
        return HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> vaultRoot(String method, String path, Object body) throws Exception {
        return vaultHttp(vaultBaseUrl(), VAULT_ROOT_TOKEN, method, path, body);
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + "/api/members" + path);
    }

    private HttpResponse<String> send(String method, String path, String body, String token) throws Exception {
        return send(method, path, body, token, Map.of());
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

    private JsonNode parse(HttpResponse<String> response) throws Exception {
        return json.readTree(response.body());
    }

    private static String uniqueUsername() {
        return "m" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static String registrationBody(String username, String email, String phone, String address) {
        return """
                {"username":"%s","displayName":"Test Member","email":"%s","phone":"%s","address":"%s"}
                """.formatted(username, email, phone, address);
    }

    @Test
    void seededMemberProfileIsDecryptedFromCiphertextOnlyStorage() throws Exception {
        HttpResponse<String> response = send("GET", "/me", null, MEMBERS_TOKEN);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode profile = parse(response);
        assertThat(profile.path("username").asText()).isEqualTo("member1");
        assertThat(profile.path("displayName").asText()).isEqualTo("Maya Member");
        assertThat(profile.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(profile.path("email").asText()).isEqualTo("member1@library.test");
        assertThat(profile.path("phone").asText()).isEqualTo("+1-555-0100");
        assertThat(profile.path("address").asText()).isEqualTo("1 Library Lane, Springfield");

        Map<String, Object> row = jdbc.sql("""
                SELECT username, display_name, status, pii_wrapped_key,
                       email_ciphertext, phone_ciphertext, address_ciphertext
                FROM members WHERE username = 'member1'
                """).query().singleRow();
        assertThat(row.get("pii_wrapped_key").toString()).startsWith("vault:v");
        String stored = row.values().stream().map(String::valueOf).reduce("", (a, b) -> a + "|" + b);
        assertThat(stored).doesNotContain("member1@library.test", "+1-555-0100", "1 Library Lane");
        assertThat(new String(Base64.getDecoder().decode(row.get("email_ciphertext").toString())))
                .doesNotContain("member1@library.test");
        assertThat(new String(Base64.getDecoder().decode(row.get("phone_ciphertext").toString())))
                .doesNotContain("+1-555-0100");
        assertThat(new String(Base64.getDecoder().decode(row.get("address_ciphertext").toString())))
                .doesNotContain("Library Lane");
    }

    @Test
    void registerUpdateSuspendReactivateAndDelinquentLifecycle() throws Exception {
        String username = uniqueUsername();
        String email = username + "@example.test";
        String phone = "+1-555-0111";
        String address = "7 Oak Street";

        HttpResponse<String> created = send("POST", "", registrationBody(username, email, phone, address),
                LIBRARIAN_TOKEN);
        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode member = parse(created);
        String memberId = member.path("id").asText();
        assertThat(member.path("username").asText()).isEqualTo(username);
        assertThat(member.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(member.path("email").asText()).isEqualTo(email);
        assertThat(member.path("phone").asText()).isEqualTo(phone);
        assertThat(member.path("address").asText()).isEqualTo(address);
        assertThat(member.path("createdAt").asText()).isNotBlank();

        Map<String, Object> beforeUpdate = jdbc.sql("""
                SELECT pii_wrapped_key, email_ciphertext, phone_ciphertext, address_ciphertext
                FROM members WHERE id = :id
                """).param("id", UUID.fromString(memberId)).query().singleRow();
        assertThat(beforeUpdate.get("pii_wrapped_key").toString()).startsWith("vault:v");
        String rawBefore = beforeUpdate.values().stream().map(String::valueOf).reduce("", (a, b) -> a + "|" + b);
        assertThat(rawBefore).doesNotContain(email, phone, address);

        String newEmail = username + ".new@example.test";
        String newPhone = "+1-555-0222";
        String newAddress = "9 Pine Road";
        HttpResponse<String> updated = send("PUT", "/" + memberId, """
                {"displayName":"Updated Member","email":"%s","phone":"%s","address":"%s"}
                """.formatted(newEmail, newPhone, newAddress), LIBRARIAN_TOKEN);
        assertThat(updated.statusCode()).isEqualTo(200);
        JsonNode updatedMember = parse(updated);
        assertThat(updatedMember.path("displayName").asText()).isEqualTo("Updated Member");
        assertThat(updatedMember.path("email").asText()).isEqualTo(newEmail);
        assertThat(updatedMember.path("phone").asText()).isEqualTo(newPhone);
        assertThat(updatedMember.path("address").asText()).isEqualTo(newAddress);

        Map<String, Object> afterUpdate = jdbc.sql("""
                SELECT pii_wrapped_key, email_ciphertext, phone_ciphertext, address_ciphertext
                FROM members WHERE id = :id
                """).param("id", UUID.fromString(memberId)).query().singleRow();
        assertThat(afterUpdate.get("email_ciphertext")).isNotEqualTo(beforeUpdate.get("email_ciphertext"));
        assertThat(afterUpdate.get("pii_wrapped_key")).isNotEqualTo(beforeUpdate.get("pii_wrapped_key"));
        String rawAfter = afterUpdate.values().stream().map(String::valueOf).reduce("", (a, b) -> a + "|" + b);
        assertThat(rawAfter).doesNotContain(newEmail, newPhone, newAddress);

        HttpResponse<String> viewed = send("GET", "/" + memberId, null, ADMIN_TOKEN);
        assertThat(viewed.statusCode()).isEqualTo(200);
        assertThat(parse(viewed).path("email").asText()).isEqualTo(newEmail);

        HttpResponse<String> suspended = send("POST", "/" + memberId + "/suspend", null, LIBRARIAN_TOKEN);
        assertThat(suspended.statusCode()).isEqualTo(200);
        assertThat(parse(suspended).path("status").asText()).isEqualTo("SUSPENDED");
        assertThat(send("POST", "/" + memberId + "/suspend", null, LIBRARIAN_TOKEN).statusCode()).isEqualTo(409);

        HttpResponse<String> reactivated = send("POST", "/" + memberId + "/reactivate", null, ADMIN_TOKEN);
        assertThat(reactivated.statusCode()).isEqualTo(200);
        assertThat(parse(reactivated).path("status").asText()).isEqualTo("ACTIVE");
        assertThat(send("POST", "/" + memberId + "/reactivate", null, LIBRARIAN_TOKEN).statusCode()).isEqualTo(409);

        HttpResponse<String> delinquent = send("POST", "/" + memberId + "/delinquent", null, LIBRARIAN_TOKEN);
        assertThat(delinquent.statusCode()).isEqualTo(200);
        assertThat(parse(delinquent).path("status").asText()).isEqualTo("DELINQUENT");

        HttpResponse<String> suspendedFromDelinquent = send("POST", "/" + memberId + "/suspend", null,
                LIBRARIAN_TOKEN);
        assertThat(suspendedFromDelinquent.statusCode()).isEqualTo(200);
        assertThat(parse(suspendedFromDelinquent).path("status").asText()).isEqualTo("SUSPENDED");

        HttpResponse<String> reactivatedFromSuspended = send("POST", "/" + memberId + "/reactivate", null,
                LIBRARIAN_TOKEN);
        assertThat(reactivatedFromSuspended.statusCode()).isEqualTo(200);
        assertThat(parse(reactivatedFromSuspended).path("status").asText()).isEqualTo("ACTIVE");

        String dbStatus = jdbc.sql("SELECT status FROM members WHERE id = :id")
                .param("id", UUID.fromString(memberId)).query(String.class).single();
        assertThat(dbStatus).isEqualTo("ACTIVE");
    }

    @Test
    void everyEndpointRequiresJwtAndRoleRulesHold() throws Exception {
        HttpResponse<String> anonList = send("GET", "", null, null);
        assertThat(anonList.statusCode()).as("body=%s headers=%s", anonList.body(), anonList.headers()).isEqualTo(401);
        assertThat(send("GET", "/me", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "", null, "not-a-jwt").statusCode()).isEqualTo(401);
        assertThat(send("GET", "", null, MembersTestTokens.untrustedToken("librarian1", List.of("librarian")))
                .statusCode()).isEqualTo(401);
        assertThat(send("GET", "", null, MembersTestTokens.expiredToken("librarian1", List.of("librarian")))
                .statusCode()).isEqualTo(401);
        assertThat(send("GET", "/me", null, MembersTestTokens.tokenWithoutRealmAccess()).statusCode())
                .isEqualTo(403);

        assertThat(send("GET", "/me", null, MEMBERS_TOKEN).statusCode()).isEqualTo(200);
        assertThat(send("GET", "", null, MEMBERS_TOKEN).statusCode()).isEqualTo(403);
        assertThat(send("GET", "/" + UUID.randomUUID(), null, MEMBERS_TOKEN).statusCode()).isEqualTo(403);
        assertThat(send("POST", "", registrationBody(uniqueUsername(), "x@example.test", "+1-555-0101", "Addr"),
                MEMBERS_TOKEN).statusCode()).isEqualTo(403);
        assertThat(send("PUT", "/" + UUID.randomUUID(), """
                {"displayName":"Nope","email":"x@example.test","phone":"+1-555-0101","address":"Addr"}
                """, MEMBERS_TOKEN).statusCode()).isEqualTo(403);
        assertThat(send("POST", "/" + UUID.randomUUID() + "/suspend", null, MEMBERS_TOKEN).statusCode())
                .isEqualTo(403);
        assertThat(send("POST", "/" + UUID.randomUUID() + "/reactivate", null, MEMBERS_TOKEN).statusCode())
                .isEqualTo(403);

        HttpResponse<String> listed = send("GET", "", null, LIBRARIAN_TOKEN);
        assertThat(listed.statusCode()).isEqualTo(200);
        JsonNode list = parse(listed);
        assertThat(list.isArray()).isTrue();
        boolean foundMember1 = false;
        for (JsonNode member : list) {
            if ("member1".equals(member.path("username").asText())) {
                foundMember1 = true;
                assertThat(member.path("email").asText()).isEqualTo("member1@library.test");
            }
        }
        assertThat(foundMember1).isTrue();

        HttpResponse<String> adminList = send("GET", "", null, ADMIN_TOKEN);
        assertThat(adminList.statusCode()).isEqualTo(200);

        HttpResponse<String> unknown = send("GET", "/me", null,
                MembersTestTokens.token("ghost-user", List.of("member")));
        assertThat(unknown.statusCode()).isEqualTo(404);
    }

    @Test
    void internalDelinquentEndpointIsIdempotentMeshOnlyAndEmitsMemberDelinquent() throws Exception {
        String username = uniqueUsername();
        HttpResponse<String> created = send("POST", "", registrationBody(username,
                username + "@example.test", "+1-555-0333", "3 Internal Way"), LIBRARIAN_TOKEN);
        assertThat(created.statusCode()).isEqualTo(201);
        String memberId = parse(created).path("id").asText();

        // PII-free internal identity lookup for service-to-service callers (no JWT, no Vault decrypt).
        HttpResponse<String> identity = send("GET", "/internal/by-username/" + username, null, null);
        assertThat(identity.statusCode()).as("body=%s", identity.body()).isEqualTo(200);
        JsonNode identityBody = parse(identity);
        assertThat(identityBody.path("id").asText()).isEqualTo(memberId);
        assertThat(identityBody.path("username").asText()).isEqualTo(username);
        assertThat(identityBody.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(identityBody.has("email")).isFalse();
        assertThat(identityBody.has("phone")).isFalse();
        assertThat(identityBody.has("address")).isFalse();
        assertThat(send("GET", "/internal/by-username/ghost-user", null, null).statusCode())
                .isEqualTo(404);

        // Mesh-only decrypted contact lookup for Notifications email delivery (no user JWT).
        HttpResponse<String> contact = send("GET", "/internal/" + memberId + "/contact", null, null);
        assertThat(contact.statusCode()).as("body=%s", contact.body()).isEqualTo(200);
        JsonNode contactBody = parse(contact);
        assertThat(contactBody.path("id").asText()).isEqualTo(memberId);
        assertThat(contactBody.path("username").asText()).isEqualTo(username);
        assertThat(contactBody.path("email").asText()).isEqualTo(username + "@example.test");
        assertThat(contactBody.has("phone")).isFalse();
        assertThat(contactBody.has("address")).isFalse();
        assertThat(send("GET", "/internal/" + UUID.randomUUID() + "/contact", null, null).statusCode())
                .isEqualTo(404);

        // No user JWT: the internal mesh-only path is permitted for service-to-service calls.
        HttpResponse<String> first = send("POST", "/internal/" + memberId + "/delinquent", null, null);
        assertThat(first.statusCode()).as("body=%s", first.body()).isEqualTo(200);
        JsonNode firstBody = parse(first);
        assertThat(firstBody.path("id").asText()).isEqualTo(memberId);
        assertThat(firstBody.path("username").asText()).isEqualTo(username);
        assertThat(firstBody.path("status").asText()).isEqualTo("DELINQUENT");
        assertThat(firstBody.path("changed").asBoolean()).isTrue();
        assertThat(firstBody.has("email")).isFalse();
        assertThat(firstBody.has("phone")).isFalse();
        assertThat(firstBody.has("address")).isFalse();

        GenericRecord event = awaitEvent(memberId, "member.delinquent", Duration.ofSeconds(10));
        GenericRecord payload = payload(event);
        assertThat(text(payload, "memberId")).isEqualTo(memberId);
        assertThat(text(payload, "status")).isEqualTo("DELINQUENT");
        assertThat(text(payload, "previousStatus")).isEqualTo("ACTIVE");
        assertThat(text(event, "actor")).isEqualTo("system");

        // Idempotent repeat: 200 with changed=false and no second event.
        HttpResponse<String> second = send("POST", "/internal/" + memberId + "/delinquent", null, null);
        assertThat(second.statusCode()).isEqualTo(200);
        assertThat(parse(second).path("status").asText()).isEqualTo("DELINQUENT");
        assertThat(parse(second).path("changed").asBoolean()).isFalse();
        List<GenericRecord> delinquentEvents = collectEvents(record -> {
            GenericRecord p = payload(record);
            return memberId.equals(text(p, "memberId")) && "member.delinquent".equals(text(p, "eventType"));
        }, 2, Duration.ofSeconds(2));
        assertThat(delinquentEvents).hasSize(1);

        // Suspended members stay SUSPENDED and are not marked delinquent.
        String suspendedUsername = uniqueUsername();
        HttpResponse<String> suspendedCreated = send("POST", "", registrationBody(suspendedUsername,
                suspendedUsername + "@example.test", "+1-555-0334", "4 Internal Way"), LIBRARIAN_TOKEN);
        String suspendedId = parse(suspendedCreated).path("id").asText();
        assertThat(send("POST", "/" + suspendedId + "/suspend", null, LIBRARIAN_TOKEN).statusCode())
                .isEqualTo(200);
        HttpResponse<String> suspendedInternal = send("POST", "/internal/" + suspendedId + "/delinquent",
                null, null);
        assertThat(suspendedInternal.statusCode()).isEqualTo(200);
        assertThat(parse(suspendedInternal).path("status").asText()).isEqualTo("SUSPENDED");
        assertThat(parse(suspendedInternal).path("changed").asBoolean()).isFalse();

        // Unknown member -> 404.
        assertThat(send("POST", "/internal/" + UUID.randomUUID() + "/delinquent", null, null).statusCode())
                .isEqualTo(404);

        // The user-facing delinquent endpoint still requires librarian/admin and emits only on transition.
        String regularUsername = uniqueUsername();
        String regularId = parse(send("POST", "", registrationBody(regularUsername,
                regularUsername + "@example.test", "+1-555-0335", "5 Internal Way"), LIBRARIAN_TOKEN))
                .path("id").asText();
        assertThat(send("POST", "/" + regularId + "/delinquent", null, MEMBERS_TOKEN).statusCode())
                .isEqualTo(403);
        assertThat(send("POST", "/" + regularId + "/delinquent", null, null).statusCode()).isEqualTo(401);
    }

    @Test
    void validatesInputAndRejectsDuplicatesAndUnknownMembers() throws Exception {
        HttpResponse<String> invalid = send("POST", "", """
                {"username":"!","displayName":"","email":"not-an-email","phone":"abc","address":""}
                """, LIBRARIAN_TOKEN);
        assertThat(invalid.statusCode()).isEqualTo(400);
        JsonNode errors = parse(invalid).path("errors");
        assertThat(errors.has("username")).isTrue();
        assertThat(errors.has("displayName")).isTrue();
        assertThat(errors.has("email")).isTrue();
        assertThat(errors.has("phone")).isTrue();
        assertThat(errors.has("address")).isTrue();

        assertThat(send("POST", "", registrationBody("member1", "dup@example.test", "+1-555-0102", "Addr"),
                LIBRARIAN_TOKEN).statusCode()).isEqualTo(409);

        assertThat(send("GET", "/" + UUID.randomUUID(), null, LIBRARIAN_TOKEN).statusCode()).isEqualTo(404);
        assertThat(send("GET", "/not-a-uuid", null, LIBRARIAN_TOKEN).statusCode()).isEqualTo(400);
        assertThat(send("PUT", "/" + UUID.randomUUID(), """
                {"displayName":"","email":"bad","phone":"x","address":""}
                """, LIBRARIAN_TOKEN).statusCode()).isEqualTo(400);
        assertThat(send("PUT", "/" + UUID.randomUUID(), """
                {"displayName":"Valid","email":"valid@example.test","phone":"+1-555-0103","address":"Addr"}
                """, LIBRARIAN_TOKEN).statusCode()).isEqualTo(404);
        assertThat(send("POST", "/" + UUID.randomUUID() + "/suspend", null, LIBRARIAN_TOKEN).statusCode())
                .isEqualTo(404);
        assertThat(send("POST", "/" + UUID.randomUUID() + "/reactivate", null, LIBRARIAN_TOKEN).statusCode())
                .isEqualTo(404);
    }

    @Test
    void publishesStatusChangesAsAvroEventsThroughOutbox() throws Exception {
        String username = uniqueUsername();
        String email = username + "@events.test";
        String correlationId = "corr-" + UUID.randomUUID();
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

        HttpResponse<String> created = send("POST", "", registrationBody(username, email, "+1-555-0120", "Event St"),
                LIBRARIAN_TOKEN, Map.of("X-Correlation-ID", correlationId, "traceparent", traceparent));
        assertThat(created.statusCode()).isEqualTo(201);
        String memberId = parse(created).path("id").asText();

        GenericRecord registered = awaitEvent(memberId, "member.registered", Duration.ofSeconds(20));
        assertThat(text(registered, "actor")).isEqualTo("librarian1");
        assertThat(text(registered, "correlationId")).isEqualTo(correlationId);
        assertThat(text(registered, "traceparent")).isEqualTo(traceparent);
        assertThat(((Number) registered.get("schemaVersion")).intValue()).isEqualTo(1);
        assertThat(UUID.fromString(text(registered, "eventId"))).isNotNull();
        assertThat(Instant.parse(text(registered, "occurredAt")))
                .isBetween(Instant.now().minusSeconds(120), Instant.now().plusSeconds(5));
        GenericRecord registeredPayload = payload(registered);
        assertThat(text(registeredPayload, "eventType")).isEqualTo("member.registered");
        assertThat(text(registeredPayload, "memberId")).isEqualTo(memberId);
        assertThat(text(registeredPayload, "username")).isEqualTo(username);
        assertThat(text(registeredPayload, "status")).isEqualTo("ACTIVE");
        assertThat(registeredPayload.get("previousStatus")).isNull();
        assertThat(registered.toString()).doesNotContain(email, "+1-555-0120", "Event St");

        HttpResponse<String> updated = send("PUT", "/" + memberId, """
                {"displayName":"Event Member","email":"%s","phone":"+1-555-0121","address":"Event Ave"}
                """.formatted(email), LIBRARIAN_TOKEN);
        assertThat(updated.statusCode()).isEqualTo(200);
        GenericRecord updatedEvent = awaitEvent(memberId, "member.updated", Duration.ofSeconds(10));
        assertThat(text(payload(updatedEvent), "displayName")).isEqualTo("Event Member");

        HttpResponse<String> suspended = send("POST", "/" + memberId + "/suspend", null, LIBRARIAN_TOKEN);
        assertThat(suspended.statusCode()).isEqualTo(200);
        GenericRecord suspendedEvent = awaitEvent(memberId, "member.suspended", Duration.ofSeconds(10));
        assertThat(text(suspendedEvent, "actor")).isEqualTo("librarian1");
        GenericRecord suspendedPayload = payload(suspendedEvent);
        assertThat(text(suspendedPayload, "username")).isEqualTo(username);
        assertThat(text(suspendedPayload, "status")).isEqualTo("SUSPENDED");
        assertThat(text(suspendedPayload, "previousStatus")).isEqualTo("ACTIVE");

        HttpResponse<String> reactivated = send("POST", "/" + memberId + "/reactivate", null, ADMIN_TOKEN);
        assertThat(reactivated.statusCode()).isEqualTo(200);
        GenericRecord reactivatedEvent = awaitEvent(memberId, "member.reactivated", Duration.ofSeconds(10));
        assertThat(text(reactivatedEvent, "actor")).isEqualTo("admin1");
        GenericRecord reactivatedPayload = payload(reactivatedEvent);
        assertThat(text(reactivatedPayload, "status")).isEqualTo("ACTIVE");
        assertThat(text(reactivatedPayload, "previousStatus")).isEqualTo("SUSPENDED");

        HttpResponse<String> delinquent = send("POST", "/" + memberId + "/delinquent", null, LIBRARIAN_TOKEN);
        assertThat(delinquent.statusCode()).isEqualTo(200);
        GenericRecord delinquentEvent = awaitEvent(memberId, "member.delinquent", Duration.ofSeconds(10));
        assertThat(text(payload(delinquentEvent), "status")).isEqualTo("DELINQUENT");
        assertThat(text(payload(delinquentEvent), "previousStatus")).isEqualTo("ACTIVE");

        awaitSchemaRegistry();
        SchemaRegistryClient client = new SchemaRegistryClient(schemaRegistryUrl, json);
        int registeredId = client.register("members.events-value", eventSchema.schemaJson());
        assertThat(registeredId).isPositive();
        assertThat(client.compatibility("members.events-value")).isEqualTo("BACKWARD");
        assertThat(client.fetchSchema(registeredId).toString()).isEqualTo(eventSchema.schema().toString());
    }

    @Test
    void verificationConsumerDecodesPublishedMemberEvents() throws Exception {
        String username = uniqueUsername();
        HttpResponse<String> created = send("POST", "", registrationBody(username, username + "@verify.test",
                "+1-555-0140", "Verifier Road"), LIBRARIAN_TOKEN);
        assertThat(created.statusCode()).isEqualTo(201);
        String memberId = parse(created).path("id").asText();
        awaitEvent(memberId, "member.registered", Duration.ofSeconds(20));
        int printed = MembersEventVerifier.run(new String[]{
                "--bootstrap", bootstrapServers(),
                "--schema-registry", schemaRegistryUrl,
                "--topic", "members.events",
                "--count", "1",
                "--timeout-ms", "20000"
        });
        assertThat(printed).isEqualTo(1);
    }

    @Test
    void disablingTransitKeyVersionFailsPiiReadsAndRestoringSucceeds() throws Exception {
        String username = uniqueUsername();
        String email = username + "@vault.test";
        HttpResponse<String> created = send("POST", "", registrationBody(username, email, "+1-555-0130",
                "10 Vault Way"), LIBRARIAN_TOKEN);
        assertThat(created.statusCode()).isEqualTo(201);
        String memberId = parse(created).path("id").asText();

        HttpResponse<String> beforeKey = vaultRoot("GET", "/v1/transit/keys/" + VAULT_KEY, null);
        assertThat(beforeKey.statusCode()).isEqualTo(200);
        int latestBefore = new ObjectMapper().readTree(beforeKey.body()).path("data").path("latest_version").asInt();

        HttpResponse<String> rotate = vaultRoot("POST", "/v1/transit/keys/" + VAULT_KEY + "/rotate", Map.of());
        assertThat(rotate.statusCode()).isIn(200, 204);
        HttpResponse<String> afterKey = vaultRoot("GET", "/v1/transit/keys/" + VAULT_KEY, null);
        int latest = new ObjectMapper().readTree(afterKey.body()).path("data").path("latest_version").asInt();
        assertThat(latest).isEqualTo(latestBefore + 1);

        try {
            // Disable older key versions for decryption: wrapped keys at v1 can no longer be unwrapped.
            HttpResponse<String> disable = vaultRoot("POST", "/v1/transit/keys/" + VAULT_KEY + "/config",
                    Map.of("min_decryption_version", latest, "min_encryption_version", latest));
            assertThat(disable.statusCode()).isIn(200, 204);

            HttpResponse<String> failed = send("GET", "/" + memberId, null, LIBRARIAN_TOKEN);
            assertThat(failed.statusCode()).isEqualTo(503);
            assertThat(parse(failed).path("detail").asText()).contains("encryption key");

            HttpResponse<String> ownFailed = send("GET", "/me", null, MEMBERS_TOKEN);
            assertThat(ownFailed.statusCode()).isEqualTo(503);

            HttpResponse<String> listFailed = send("GET", "", null, LIBRARIAN_TOKEN);
            assertThat(listFailed.statusCode()).isEqualTo(503);
        } finally {
            HttpResponse<String> restore = vaultRoot("POST", "/v1/transit/keys/" + VAULT_KEY + "/config",
                    Map.of("min_decryption_version", 1, "min_encryption_version", 0));
            assertThat(restore.statusCode()).isIn(200, 204);
        }

        HttpResponse<String> restored = send("GET", "/" + memberId, null, LIBRARIAN_TOKEN);
        assertThat(restored.statusCode()).isEqualTo(200);
        JsonNode member = parse(restored);
        assertThat(member.path("email").asText()).isEqualTo(email);
        assertThat(member.path("phone").asText()).isEqualTo("+1-555-0130");
        assertThat(member.path("address").asText()).isEqualTo("10 Vault Way");
        assertThat(send("GET", "/me", null, MEMBERS_TOKEN).statusCode()).isEqualTo(200);
    }

    @Test
    void openApiDocumentationIncludesStatusesAndEndpoints() throws Exception {
        HttpResponse<String> response = send("GET", "/v3/api-docs", null, null);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode doc = parse(response);
        assertThat(doc.path("openapi").asText()).startsWith("3.1");
        assertThat(doc.path("paths").has("/me")).as("paths=%s", doc.path("paths").propertyNames()).isTrue();
        assertThat(doc.path("paths").has("/{id}")).isTrue();
        assertThat(doc.path("paths").has("/{id}/suspend")).isTrue();
        assertThat(doc.path("paths").has("/{id}/reactivate")).isTrue();
        assertThat(doc.path("paths").has("/{id}/delinquent")).isTrue();
        assertThat(doc.path("paths").size()).as("paths=%s", doc.path("paths").propertyNames()).isGreaterThanOrEqualTo(6);
        assertThat(doc.path("info").path("description").asText())
                .contains("ACTIVE", "SUSPENDED", "DELINQUENT");
        assertThat(containsStatusEnum(doc)).isTrue();
    }

    private static boolean containsStatusEnum(JsonNode node) {
        if (node.isObject()) {
            JsonNode values = node.path("enum");
            if (values.isArray() && values.size() == 3) {
                List<String> names = new ArrayList<>();
                values.forEach(value -> names.add(value.asText()));
                if (names.containsAll(List.of("ACTIVE", "SUSPENDED", "DELINQUENT"))) {
                    return true;
                }
            }
            for (JsonNode child : node) {
                if (containsStatusEnum(child)) {
                    return true;
                }
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                if (containsStatusEnum(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    private GenericRecord awaitEvent(String memberId, String eventType, Duration timeout) throws Exception {
        return awaitEvent(record -> {
            GenericRecord payload = payload(record);
            return memberId.equals(text(payload, "memberId"))
                    && eventType.equals(text(payload, "eventType"));
        }, timeout);
    }

    private GenericRecord awaitEvent(Predicate<GenericRecord> matcher, Duration timeout) throws Exception {
        List<GenericRecord> found = collectEvents(matcher, 1, timeout);
        if (found.isEmpty()) {
            throw new AssertionError("Expected member event was not observed within " + timeout);
        }
        return found.get(0);
    }

    private List<GenericRecord> collectEvents(Predicate<GenericRecord> matcher, int expected,
                                              Duration timeout) throws Exception {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers());
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "members-test-" + UUID.randomUUID());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        SchemaRegistryClient reader = new SchemaRegistryClient(schemaRegistryUrl, json);
        List<GenericRecord> found = new ArrayList<>();
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(properties)) {
            List<TopicPartition> partitions = consumer.partitionsFor("members.events").stream()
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
}
