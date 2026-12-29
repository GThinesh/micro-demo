package com.microdemo.catalog;

import com.microdemo.catalog.events.CatalogEventSchema;
import com.microdemo.catalog.events.EventBackendException;
import com.microdemo.catalog.events.SchemaRegistryClient;
import com.microdemo.catalog.grpc.CatalogGrpcServer;
import com.microdemo.catalog.grpc.CatalogInventoryGrpc;
import com.microdemo.catalog.grpc.ReleaseCopiesRequest;
import com.microdemo.catalog.grpc.ReleaseCopiesResponse;
import com.microdemo.catalog.grpc.ReserveCopiesRequest;
import com.microdemo.catalog.grpc.ReserveCopiesResponse;
import com.microdemo.catalog.tools.CatalogEventVerifier;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.health.v1.HealthCheckRequest;
import io.grpc.health.v1.HealthCheckResponse;
import io.grpc.health.v1.HealthGrpc;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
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
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CatalogApiIntegrationTest {

    private static final String CLEAN_CODE_ID = "11111111-1111-1111-1111-111111111111";
    private static final String LIBRARY_BOOK_ID = "44444444-4444-4444-4444-444444444444";
    private static final String TEST_ISSUER = "http://localhost:8000/auth/realms/library";
    private static final String TEST_KEY_ID = "catalog-test-signing-key";
    private static final String MINIO_USER = "minio";
    private static final String MINIO_PASSWORD = "minio-test-secret";
    private static final String MINIO_BUCKET = "catalog-media";
    private static final byte[] COVER_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAADwAAABaCAIAAABrM6JiAAAAb0lEQVR4nO3OQQ3AMAwAsSAagTEs6nLYJzfJkgF4zvv8zqwPpMOkpaUDpKWlA6SlpQOkpaUDpKWlA6SlpQOkpaUDpKWlA6SlpQOkpaUDpKWlA6SlpQOkpaUDpKWlA6SlpQOkpaUDpKWlA2Z98CF9ARrhBvU7LEjlAAAAAElFTkSuQmCC");
    private static final byte[] COVER_PNG_2 = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAABCAIAAAB2XpiaAAAADUlEQVR4nGPQz3aFIwAWWwN9G6cg7QAAAABJRU5ErkJggg==");
    private static final byte[] EBOOK_PDF = Base64.getDecoder().decode(
            "JVBERi0xLjQKMSAwIG9iajw8L1R5cGUvQ2F0YWxvZy9QYWdlcyAyIDAgUj4+ZW5kb2JqCjIgMCBvYmo8PC9UeXBlL1BhZ2VzL0tpZHNbMyAwIFJdL0NvdW50IDE+PmVuZG9iagozIDAgb2JqPDwvVHlwZS9QYWdlL1BhcmVudCAyIDAgUi9NZWRpYUJveFswIDAgMjAwIDIwMF0+PmVuZG9iagp0cmFpbGVyPDwvUm9vdCAxIDAgUj4+CiUlRU9GCg==");

    private static final KeyPair SIGNING_KEYS = generateRsaKeyPair();
    private static final KeyPair UNTRUSTED_KEYS = generateRsaKeyPair();
    private static final HttpServer JWKS_SERVER = startJwksServer();

    private static final String MEMBER_TOKEN = token("member1", List.of("member"));
    private static final String LIBRARIAN_TOKEN = token("librarian1", List.of("librarian"));
    private static final String ADMIN_TOKEN = token("admin1", List.of("admin"));

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16.16-alpine")
            .withDatabaseName("catalog")
            .withUsername("catalog")
            .withPassword("catalog");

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
            .withEnv("MINIO_DEFAULT_BUCKETS", MINIO_BUCKET)
            .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000)
                    .withStartupTimeout(Duration.ofSeconds(120)));

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> "http://127.0.0.1:" + JWKS_SERVER.getAddress().getPort() + "/certs");
        registry.add("catalog.events.kafka-bootstrap-servers", CatalogApiIntegrationTest::bootstrapServers);
        registry.add("catalog.events.schema-registry-url", REDPANDA::getSchemaRegistryAddress);
        registry.add("catalog.outbox.poll-interval-ms", () -> "200");
        registry.add("catalog.s3.endpoint", () -> "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000));
        registry.add("catalog.s3.access-key", () -> MINIO_USER);
        registry.add("catalog.s3.secret-key", () -> MINIO_PASSWORD);
        registry.add("catalog.s3.bucket", () -> MINIO_BUCKET);
        registry.add("catalog.s3.region", () -> "us-east-1");
        registry.add("catalog.grpc.port", () -> "0");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    CatalogGrpcServer grpcServer;

    @Autowired
    CatalogEventSchema eventSchema;

    @Value("${catalog.events.schema-registry-url}")
    String schemaRegistryUrl;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    private static String bootstrapServers() {
        return REDPANDA.getBootstrapServers().replace("PLAINTEXT://", "");
    }

    @AfterAll
    static void stopJwksServer() {
        JWKS_SERVER.stop(0);
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + "/api/catalog" + path);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> send(String method, String path, String body, String bearerToken) throws Exception {
        return send(method, path, body, bearerToken, Map.of());
    }

    private HttpResponse<String> send(String method, String path, String body, String bearerToken,
                                      Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        headers.forEach(builder::header);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode parse(HttpResponse<String> response) throws Exception {
        return json.readTree(response.body());
    }

    private HttpResponse<byte[]> getBytes(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> upload(String path, String partName, String filename, String contentType,
                                        byte[] data, String bearerToken) throws Exception {
        String boundary = "----catalog-test-" + UUID.randomUUID();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + partName + "\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(data);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private S3Client minioClient() {
        return S3Client.builder()
                .endpointOverride(URI.create("http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000)))
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(MINIO_USER, MINIO_PASSWORD)))
                .forcePathStyle(true)
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }

    private String createBookForMedia(String isbn, String title) throws Exception {
        HttpResponse<String> created = send("POST", "/books", """
                {"title":"%s","author":"Media Author","isbn":"%s","subject":"Storage"}
                """.formatted(title, isbn), LIBRARIAN_TOKEN);
        assertThat(created.statusCode()).isEqualTo(201);
        return parse(created).path("id").asText();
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
                """.formatted(isbn), LIBRARIAN_TOKEN);
        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode book = parse(created);
        String bookId = book.path("id").asText();
        assertThat(book.path("title").asText()).isEqualTo("Domain-Driven Design");
        assertThat(book.path("totalCopies").asInt()).isEqualTo(3);
        assertThat(book.path("availableCopies").asInt()).isEqualTo(3);
        assertThat(book.path("copies")).hasSize(3);

        String barcode = "DDD-" + UUID.randomUUID();
        HttpResponse<String> addedCopy = send("POST", "/books/" + bookId + "/copies",
                "{\"barcode\":\"" + barcode + "\"}", LIBRARIAN_TOKEN);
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
                """.formatted(isbn), LIBRARIAN_TOKEN);
        assertThat(edited.statusCode()).isEqualTo(200);
        assertThat(parse(edited).path("title").asText()).isEqualTo("Domain-Driven Design (Blue Book)");

        HttpResponse<String> updatedCopy = send("PUT", "/books/" + bookId + "/copies/" + copyId,
                "{\"barcode\":\"" + barcode + "\",\"available\":false}", LIBRARIAN_TOKEN);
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
    void storesCoverAndEbookInMinioThroughS3AndServesThemThroughCatalog() throws Exception {
        String bookId = createBookForMedia(isbn13(951), "Media Storage One");
        String coverPath = "/books/" + bookId + "/cover";
        String ebookPath = "/books/" + bookId + "/ebook";

        JsonNode created = parse(get("/books/" + bookId));
        assertThat(created.path("coverUrl").isNull()).isTrue();
        assertThat(created.path("ebookUrl").isNull()).isTrue();

        // Prime the detail and list caches before the upload to prove invalidation.
        assertThat(findBook(parse(get("/books")), "Media Storage One").path("coverUrl").isNull()).isTrue();

        HttpResponse<byte[]> coverUpload = upload(coverPath, "file", "cover.png", "image/png", COVER_PNG, LIBRARIAN_TOKEN);
        assertThat(coverUpload.statusCode()).isEqualTo(200);
        JsonNode afterCover = json.readTree(coverUpload.body());
        String coverUrl = "/api/catalog/books/" + bookId + "/cover";
        assertThat(afterCover.path("coverUrl").asText()).isEqualTo(coverUrl);
        assertThat(afterCover.path("ebookUrl").isNull()).isTrue();
        assertThat(afterCover.path("title").asText()).isEqualTo("Media Storage One");

        String coverKey = jdbc.sql("SELECT cover_object_key FROM books WHERE id = :id")
                .param("id", UUID.fromString(bookId)).query(String.class).single();
        assertThat(coverKey).startsWith("books/" + bookId + "/cover-").endsWith(".png");

        try (S3Client s3 = minioClient()) {
            ResponseBytes<GetObjectResponse> stored = s3.getObject(
                    GetObjectRequest.builder().bucket(MINIO_BUCKET).key(coverKey).build(),
                    ResponseTransformer.toBytes());
            assertThat(stored.asByteArray()).isEqualTo(COVER_PNG);
            assertThat(stored.response().contentType()).isEqualTo("image/png");
        }

        // Cover upload invalidates detail + list caches.
        assertThat(parse(get("/books/" + bookId)).path("coverUrl").asText()).isEqualTo(coverUrl);
        assertThat(findBook(parse(get("/books")), "Media Storage One").path("coverUrl").asText())
                .isEqualTo(coverUrl);

        HttpResponse<byte[]> coverBytes = getBytes(coverPath);
        assertThat(coverBytes.statusCode()).isEqualTo(200);
        assertThat(coverBytes.headers().firstValue("Content-Type").orElse("")).startsWith("image/png");
        assertThat(coverBytes.body()).isEqualTo(COVER_PNG);

        HttpResponse<byte[]> ebookUpload = upload(ebookPath, "file", "ebook.pdf", "application/pdf",
                EBOOK_PDF, LIBRARIAN_TOKEN);
        assertThat(ebookUpload.statusCode()).isEqualTo(200);
        JsonNode afterEbook = json.readTree(ebookUpload.body());
        String ebookUrl = "/api/catalog/books/" + bookId + "/ebook";
        assertThat(afterEbook.path("ebookUrl").asText()).isEqualTo(ebookUrl);
        assertThat(afterEbook.path("coverUrl").asText()).isEqualTo(coverUrl);

        String ebookKey = jdbc.sql("SELECT ebook_object_key FROM books WHERE id = :id")
                .param("id", UUID.fromString(bookId)).query(String.class).single();
        assertThat(ebookKey).startsWith("books/" + bookId + "/ebook-").endsWith(".pdf");

        try (S3Client s3 = minioClient()) {
            ResponseBytes<GetObjectResponse> stored = s3.getObject(
                    GetObjectRequest.builder().bucket(MINIO_BUCKET).key(ebookKey).build(),
                    ResponseTransformer.toBytes());
            assertThat(stored.asByteArray()).isEqualTo(EBOOK_PDF);
            assertThat(stored.response().contentType()).isEqualTo("application/pdf");
        }

        HttpResponse<byte[]> ebookBytes = getBytes(ebookPath);
        assertThat(ebookBytes.statusCode()).isEqualTo(200);
        assertThat(ebookBytes.headers().firstValue("Content-Type").orElse("")).startsWith("application/pdf");
        assertThat(ebookBytes.body()).isEqualTo(EBOOK_PDF);

        // Replacing the cover stores a new object and removes the old one.
        HttpResponse<byte[]> replaced = upload(coverPath, "file", "cover.png", "image/png", COVER_PNG_2, LIBRARIAN_TOKEN);
        assertThat(replaced.statusCode()).isEqualTo(200);
        String newCoverKey = jdbc.sql("SELECT cover_object_key FROM books WHERE id = :id")
                .param("id", UUID.fromString(bookId)).query(String.class).single();
        assertThat(newCoverKey).isNotEqualTo(coverKey);
        assertThat(getBytes(coverPath).body()).isEqualTo(COVER_PNG_2);
        try (S3Client s3 = minioClient()) {
            assertThatThrownBy(() -> s3.headObject(builder -> builder.bucket(MINIO_BUCKET).key(coverKey)))
                    .isInstanceOf(software.amazon.awssdk.services.s3.model.S3Exception.class);
        }

        JsonNode finalDetail = parse(get("/books/" + bookId));
        assertThat(finalDetail.path("coverUrl").asText()).isEqualTo(coverUrl);
        assertThat(finalDetail.path("ebookUrl").asText()).isEqualTo(ebookUrl);
        assertThat(getBytes(ebookPath).body()).isEqualTo(EBOOK_PDF);
    }

    @Test
    void rejectsInvalidMediaUploadsWithClientErrors() throws Exception {
        String bookId = createBookForMedia(isbn13(952), "Media Validation");
        String coverPath = "/books/" + bookId + "/cover";
        String ebookPath = "/books/" + bookId + "/ebook";

        assertThat(getBytes(coverPath).statusCode()).isEqualTo(404);
        assertThat(getBytes(ebookPath).statusCode()).isEqualTo(404);

        HttpResponse<byte[]> wrongCoverType = upload(coverPath, "file", "cover.txt", "text/plain", "hello".getBytes(), LIBRARIAN_TOKEN);
        assertThat(wrongCoverType.statusCode()).isEqualTo(415);
        HttpResponse<byte[]> wrongEbookType = upload(ebookPath, "file", "ebook.png", "image/png", COVER_PNG, LIBRARIAN_TOKEN);
        assertThat(wrongEbookType.statusCode()).isEqualTo(415);

        byte[] tooBigCover = new byte[2 * 1024 * 1024 + 1];
        HttpResponse<byte[]> oversizedCover = upload(coverPath, "file", "cover.png", "image/png", tooBigCover, LIBRARIAN_TOKEN);
        assertThat(oversizedCover.statusCode()).isEqualTo(413);
        byte[] tooBigEbook = new byte[10 * 1024 * 1024 + 1];
        HttpResponse<byte[]> oversizedEbook = upload(ebookPath, "file", "ebook.pdf", "application/pdf", tooBigEbook, LIBRARIAN_TOKEN);
        assertThat(oversizedEbook.statusCode()).isEqualTo(413);

        HttpResponse<byte[]> emptyCover = upload(coverPath, "file", "cover.png", "image/png", new byte[0], LIBRARIAN_TOKEN);
        assertThat(emptyCover.statusCode()).isEqualTo(400);

        HttpResponse<String> jsonUpload = send("PUT", coverPath, "{}", LIBRARIAN_TOKEN);
        assertThat(jsonUpload.statusCode()).isEqualTo(415);

        HttpResponse<byte[]> missingPart = upload(coverPath, "wrong", "cover.png", "image/png", COVER_PNG, LIBRARIAN_TOKEN);
        assertThat(missingPart.statusCode()).isEqualTo(400);

        HttpResponse<byte[]> missingBook = upload("/books/" + UUID.randomUUID() + "/cover", "file", "cover.png",
                "image/png", COVER_PNG, LIBRARIAN_TOKEN);
        assertThat(missingBook.statusCode()).isEqualTo(404);
    }

    @Test
    void mediaUploadsRequireLibrarianOrAdminRoleWhileReadsArePublic() throws Exception {
        String bookId = createBookForMedia(isbn13(953), "Media Roles");
        String coverPath = "/books/" + bookId + "/cover";
        String ebookPath = "/books/" + bookId + "/ebook";

        assertThat(upload(coverPath, "file", "cover.png", "image/png", COVER_PNG, null).statusCode())
                .isEqualTo(401);
        assertThat(upload(coverPath, "file", "cover.png", "image/png", COVER_PNG, MEMBER_TOKEN).statusCode())
                .isEqualTo(403);
        assertThat(upload(ebookPath, "file", "ebook.pdf", "application/pdf", EBOOK_PDF, MEMBER_TOKEN).statusCode())
                .isEqualTo(403);
        assertThat(upload(coverPath, "file", "cover.png", "image/png", COVER_PNG, ADMIN_TOKEN).statusCode())
                .isEqualTo(200);
        assertThat(upload(ebookPath, "file", "ebook.pdf", "application/pdf", EBOOK_PDF, LIBRARIAN_TOKEN).statusCode())
                .isEqualTo(200);

        assertThat(getBytes(coverPath).statusCode()).isEqualTo(200);
        assertThat(getBytes(ebookPath).statusCode()).isEqualTo(200);
    }

    @Test
    void cacheAsideServesSecondReadFromRedisAndInvalidatesOnWrites() throws Exception {
        String isbn = isbn13(901);
        HttpResponse<String> created = send("POST", "/books", """
                {"title":"Cache Aside One","author":"Ada","isbn":"%s","subject":"Caching"}
                """.formatted(isbn), LIBRARIAN_TOKEN);
        assertThat(created.statusCode()).isEqualTo(201);
        String bookId = parse(created).path("id").asText();

        double missesBefore = cacheCounter("miss");
        double hitsBefore = cacheCounter("hit");

        JsonNode first = parse(get("/books/" + bookId));
        assertThat(first.path("title").asText()).isEqualTo("Cache Aside One");
        assertThat(cacheCounter("miss")).isEqualTo(missesBefore + 1);
        assertThat(cacheCounter("hit")).isEqualTo(hitsBefore);

        JsonNode second = parse(get("/books/" + bookId));
        assertThat(second.path("title").asText()).isEqualTo("Cache Aside One");
        assertThat(cacheCounter("hit")).isEqualTo(hitsBefore + 1);
        assertThat(cacheCounter("miss")).isEqualTo(missesBefore + 1);

        // Creating the book invalidated the list key, so the first list read misses
        // and populates the cache; the second list read is a hit.
        double listMissesBefore = cacheCounter("miss");
        double listHitsBefore = cacheCounter("hit");
        JsonNode listed = parse(get("/books"));
        assertThat(findBook(listed, "Cache Aside One").path("id").asText()).isEqualTo(bookId);
        assertThat(cacheCounter("miss")).isEqualTo(listMissesBefore + 1);
        assertThat(cacheCounter("hit")).isEqualTo(listHitsBefore);
        JsonNode listedAgain = parse(get("/books"));
        assertThat(findBook(listedAgain, "Cache Aside One").path("id").asText()).isEqualTo(bookId);
        assertThat(cacheCounter("hit")).isEqualTo(listHitsBefore + 1);
        assertThat(cacheCounter("miss")).isEqualTo(listMissesBefore + 1);

        // Updating the book invalidates detail + list; the next read must not be stale.
        HttpResponse<String> updated = send("PUT", "/books/" + bookId, """
                {"title":"Cache Aside Two","author":"Ada","isbn":"%s","subject":"Caching"}
                """.formatted(isbn), LIBRARIAN_TOKEN);
        assertThat(updated.statusCode()).isEqualTo(200);

        double detailMissesBefore = cacheCounter("miss");
        JsonNode afterUpdate = parse(get("/books/" + bookId));
        assertThat(afterUpdate.path("title").asText()).isEqualTo("Cache Aside Two");
        assertThat(cacheCounter("miss")).isEqualTo(detailMissesBefore + 1);
        JsonNode afterUpdateAgain = parse(get("/books/" + bookId));
        assertThat(afterUpdateAgain.path("title").asText()).isEqualTo("Cache Aside Two");
        assertThat(cacheCounter("hit")).isEqualTo(listHitsBefore + 2);

        double listMissesAfterUpdate = cacheCounter("miss");
        JsonNode listedAfterUpdate = parse(get("/books"));
        assertThat(findBook(listedAfterUpdate, "Cache Aside Two").path("id").asText()).isEqualTo(bookId);
        assertThat(cacheCounter("miss")).isEqualTo(listMissesAfterUpdate + 1);

        // Adding and updating a copy invalidate both detail and list entries.
        String barcode = "CACHE-" + UUID.randomUUID();
        HttpResponse<String> added = send("POST", "/books/" + bookId + "/copies",
                "{\"barcode\":\"" + barcode + "\"}", LIBRARIAN_TOKEN);
        assertThat(added.statusCode()).isEqualTo(201);
        String copyId = parse(added).path("id").asText();

        JsonNode detailAfterAdd = parse(get("/books/" + bookId));
        assertThat(detailAfterAdd.path("totalCopies").asInt()).isEqualTo(4);
        assertThat(findBook(parse(get("/books")), "Cache Aside Two").path("totalCopies").asInt())
                .isEqualTo(4);

        HttpResponse<String> copyUpdated = send("PUT", "/books/" + bookId + "/copies/" + copyId,
                "{\"barcode\":\"" + barcode + "\",\"available\":false}", LIBRARIAN_TOKEN);
        assertThat(copyUpdated.statusCode()).isEqualTo(200);

        JsonNode detailAfterCopyUpdate = parse(get("/books/" + bookId));
        assertThat(detailAfterCopyUpdate.path("totalCopies").asInt()).isEqualTo(4);
        assertThat(detailAfterCopyUpdate.path("availableCopies").asInt()).isEqualTo(3);
        assertThat(findBook(parse(get("/books")), "Cache Aside Two").path("availableCopies").asInt())
                .isEqualTo(3);
    }

    private double cacheCounter(String result) throws Exception {
        HttpResponse<String> response = get("/actuator/metrics/catalog.cache.gets?tag=result:" + result);
        assertThat(response.statusCode()).isEqualTo(200);
        for (JsonNode measurement : parse(response).path("measurements")) {
            if ("COUNT".equals(measurement.path("statistic").asText())) {
                return measurement.path("value").asDouble();
            }
        }
        throw new AssertionError("catalog.cache.gets counter has no COUNT measurement");
    }

    @Test
    void rejectsInvalidAndDuplicateInput() throws Exception {
        HttpResponse<String> invalid = send("POST", "/books", """
                {"title":"","author":"","isbn":"nope","subject":"","description":""}
                """, LIBRARIAN_TOKEN);
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat(parse(invalid).path("errors").has("title")).isTrue();

        HttpResponse<String> duplicateIsbn = send("POST", "/books", """
                {"title":"Another Book","author":"Someone","isbn":"9780132350884","subject":"Software"}
                """, LIBRARIAN_TOKEN);
        assertThat(duplicateIsbn.statusCode()).isEqualTo(409);

        HttpResponse<String> missing = get("/books/" + UUID.randomUUID());
        assertThat(missing.statusCode()).isEqualTo(404);

        HttpResponse<String> duplicateBarcode = send("POST", "/books/" + CLEAN_CODE_ID + "/copies",
                "{\"barcode\":\"CC-001\"}", LIBRARIAN_TOKEN);
        assertThat(duplicateBarcode.statusCode()).isEqualTo(409);

        HttpResponse<String> dashesOnly = send("POST", "/books", """
                {"title":"Dashes","author":"Someone","isbn":"----------","subject":"Software"}
                """, LIBRARIAN_TOKEN);
        assertThat(dashesOnly.statusCode()).isEqualTo(400);

        HttpResponse<String> badChecksum = send("POST", "/books", """
                {"title":"Bad Checksum","author":"Someone","isbn":"9780132350885","subject":"Software"}
                """, LIBRARIAN_TOKEN);
        assertThat(badChecksum.statusCode()).isEqualTo(400);

        HttpResponse<String> malformedId = get("/books/not-a-uuid");
        assertThat(malformedId.statusCode()).isEqualTo(400);

        HttpResponse<String> copyOnMissingBook = send("POST", "/books/" + UUID.randomUUID() + "/copies",
                "{\"barcode\":\"MISSING-1\"}", LIBRARIAN_TOKEN);
        assertThat(copyOnMissingBook.statusCode()).isEqualTo(404);

        HttpResponse<String> missingCopy = send("PUT", "/books/" + CLEAN_CODE_ID + "/copies/" + UUID.randomUUID(),
                "{\"barcode\":\"CC-999\",\"available\":true}", LIBRARIAN_TOKEN);
        assertThat(missingCopy.statusCode()).isEqualTo(404);

        HttpResponse<String> copiesOfMissingBook = get("/books/" + UUID.randomUUID() + "/copies");
        assertThat(copiesOfMissingBook.statusCode()).isEqualTo(404);
    }

    @Test
    void protectedWritesRequireAValidKeycloakTokenAndLibrarianOrAdminRole() throws Exception {
        String bookBody = """
                {"title":"Secure Patterns","author":"Ada Lovelace","isbn":"%s","subject":"Security"}
                """.formatted(isbn13(101));

        HttpResponse<String> noToken = send("POST", "/books", bookBody, null);
        assertThat(noToken.statusCode()).isEqualTo(401);

        HttpResponse<String> malformedToken = send("POST", "/books", bookBody, "not-a-jwt");
        assertThat(malformedToken.statusCode()).isEqualTo(401);

        HttpResponse<String> wrongSignature = send("POST", "/books", bookBody, signedToken(UNTRUSTED_KEYS, "member1", List.of("librarian")));
        assertThat(wrongSignature.statusCode()).isEqualTo(401);

        HttpResponse<String> expiredToken = send("POST", "/books", bookBody, expiredToken("librarian1", List.of("librarian")));
        assertThat(expiredToken.statusCode()).isEqualTo(401);

        HttpResponse<String> memberWrite = send("POST", "/books", bookBody, MEMBER_TOKEN);
        assertThat(memberWrite.statusCode()).isEqualTo(403);

        HttpResponse<String> noRolesWrite = send("POST", "/books", bookBody, tokenWithoutRealmAccess("guest"));
        assertThat(noRolesWrite.statusCode()).isEqualTo(403);

        HttpResponse<String> librarianWrite = send("POST", "/books", bookBody, LIBRARIAN_TOKEN);
        assertThat(librarianWrite.statusCode()).isEqualTo(201);
        String bookId = parse(librarianWrite).path("id").asText();

        HttpResponse<String> memberEdit = send("PUT", "/books/" + bookId, bookBody, MEMBER_TOKEN);
        assertThat(memberEdit.statusCode()).isEqualTo(403);

        HttpResponse<String> adminEdit = send("PUT", "/books/" + bookId, bookBody, ADMIN_TOKEN);
        assertThat(adminEdit.statusCode()).isEqualTo(200);

        HttpResponse<String> anonymousRead = get("/books/" + bookId);
        assertThat(anonymousRead.statusCode()).isEqualTo(200);
    }


    @Test
    void catalogChangesPublishAvroEnvelopesThroughOutbox() throws Exception {
        String isbn = isbn13(801);
        String correlationId = "corr-" + UUID.randomUUID();
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        HttpResponse<String> created = send("POST", "/books", """
                {"title":"Event Driven Catalog","author":"Frank","isbn":"%s","subject":"Events"}
                """.formatted(isbn), LIBRARIAN_TOKEN,
                Map.of("X-Correlation-ID", correlationId, "traceparent", traceparent));
        assertThat(created.statusCode()).isEqualTo(201);
        String bookId = parse(created).path("id").asText();

        GenericRecord createdEvent = awaitEvent(bookId, "book.created", Duration.ofSeconds(20));
        assertThat(text(createdEvent, "actor")).isEqualTo("librarian1");
        assertThat(text(createdEvent, "correlationId")).isEqualTo(correlationId);
        assertThat(text(createdEvent, "traceparent")).isEqualTo(traceparent);
        assertThat(((Number) createdEvent.get("schemaVersion")).intValue()).isEqualTo(1);
        assertThat(UUID.fromString(text(createdEvent, "eventId"))).isNotNull();
        Instant occurredAt = Instant.parse(text(createdEvent, "occurredAt"));
        assertThat(occurredAt).isBetween(Instant.now().minusSeconds(120), Instant.now().plusSeconds(5));
        GenericRecord createdPayload = payload(createdEvent);
        assertThat(text(createdPayload, "eventType")).isEqualTo("book.created");
        assertThat(text(createdPayload, "bookId")).isEqualTo(bookId);
        assertThat(text(createdPayload, "title")).isEqualTo("Event Driven Catalog");
        assertThat(text(createdPayload, "author")).isEqualTo("Frank");
        assertThat(text(createdPayload, "isbn")).isEqualTo(isbn);
        assertThat(text(createdPayload, "subject")).isEqualTo("Events");
        assertThat(createdPayload.get("copyId")).isNull();

        HttpResponse<String> updated = send("PUT", "/books/" + bookId, """
                {"title":"Event Driven Catalog 2","author":"Frank","isbn":"%s","subject":"Events"}
                """.formatted(isbn), LIBRARIAN_TOKEN);
        assertThat(updated.statusCode()).isEqualTo(200);
        GenericRecord updatedEvent = awaitEvent(bookId, "book.updated", Duration.ofSeconds(10));
        assertThat(text(updatedEvent, "actor")).isEqualTo("librarian1");
        assertThat(UUID.fromString(text(updatedEvent, "correlationId"))).isNotNull();
        assertThat(text(updatedEvent, "traceparent"))
                .matches("00-[0-9a-f]{32}-[0-9a-f]{16}-01");
        assertThat(text(payload(updatedEvent), "title")).isEqualTo("Event Driven Catalog 2");

        String barcode = "EV-" + UUID.randomUUID();
        HttpResponse<String> added = send("POST", "/books/" + bookId + "/copies",
                "{\"barcode\":\"" + barcode + "\"}", LIBRARIAN_TOKEN);
        assertThat(added.statusCode()).isEqualTo(201);
        String copyId = parse(added).path("id").asText();
        GenericRecord copyCreated = awaitEventForCopy(bookId, copyId, "copy.created", Duration.ofSeconds(10));
        GenericRecord copyCreatedPayload = payload(copyCreated);
        assertThat(text(copyCreatedPayload, "bookId")).isEqualTo(bookId);
        assertThat(text(copyCreatedPayload, "copyId")).isEqualTo(copyId);
        assertThat(text(copyCreatedPayload, "barcode")).isEqualTo(barcode);
        assertThat(copyCreatedPayload.get("available")).isEqualTo(true);

        HttpResponse<String> updatedCopy = send("PUT", "/books/" + bookId + "/copies/" + copyId,
                "{\"barcode\":\"" + barcode + "\",\"available\":false}", ADMIN_TOKEN);
        assertThat(updatedCopy.statusCode()).isEqualTo(200);
        GenericRecord copyUpdated = awaitEventForCopy(bookId, copyId, "copy.updated", Duration.ofSeconds(10));
        assertThat(text(copyUpdated, "actor")).isEqualTo("admin1");
        assertThat(payload(copyUpdated).get("available")).isEqualTo(false);

        awaitSchemaRegistry();
        SchemaRegistryClient client = new SchemaRegistryClient(schemaRegistryUrl, json);
        int registeredId = client.register("catalog.events-value", eventSchema.schemaJson());
        assertThat(registeredId).isPositive();
        assertThat(client.compatibility("catalog.events-value")).isEqualTo("BACKWARD");
        assertThat(client.fetchSchema(registeredId).toString()).isEqualTo(eventSchema.schema().toString());
    }

    @Test
    void rolledBackMutationLeavesNoOutboxRowOrEvent() throws Exception {
        String copyId = "a1111111-1111-1111-1111-111111111112";
        long outboxBefore = jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single();

        HttpResponse<String> conflict = send("PUT",
                "/books/" + CLEAN_CODE_ID + "/copies/" + copyId,
                "{\"barcode\":\"CC-001\",\"available\":false}", LIBRARIAN_TOKEN);
        assertThat(conflict.statusCode()).isEqualTo(409);

        long outboxAfter = jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single();
        assertThat(outboxAfter).isEqualTo(outboxBefore);
        List<GenericRecord> events = collectEvents(record -> {
            GenericRecord payload = payload(record);
            return copyId.equals(text(payload, "copyId"))
                    && "copy.updated".equals(text(payload, "eventType"));
        }, Integer.MAX_VALUE, Duration.ofMillis(1500));
        assertThat(events).isEmpty();

        JsonNode detail = parse(get("/books/" + CLEAN_CODE_ID));
        for (JsonNode copy : detail.path("copies")) {
            if (copyId.equals(copy.path("id").asText())) {
                assertThat(copy.path("barcode").asText()).isEqualTo("CC-002");
                assertThat(copy.path("available").asBoolean()).isTrue();
            }
        }
    }

    @Test
    void redeliveredOutboxRowIsRepublishedWithoutBreakingThePoller() throws Exception {
        String isbn = isbn13(802);
        HttpResponse<String> created = send("POST", "/books", """
                {"title":"Redelivery Catalog","author":"Ada","isbn":"%s","subject":"Events"}
                """.formatted(isbn), LIBRARIAN_TOKEN);
        assertThat(created.statusCode()).isEqualTo(201);
        String bookId = parse(created).path("id").asText();
        GenericRecord first = awaitEvent(bookId, "book.created", Duration.ofSeconds(20));
        UUID eventId = UUID.fromString(text(first, "eventId"));
        awaitCondition(() -> jdbc.sql(
                "SELECT count(*) FROM outbox WHERE id = :id AND published_at IS NOT NULL")
                .param("id", eventId).query(Long.class).single() == 1, Duration.ofSeconds(5));

        int reset = jdbc.sql("UPDATE outbox SET published_at = NULL WHERE id = :id")
                .param("id", eventId).update();
        assertThat(reset).isEqualTo(1);

        List<GenericRecord> deliveries = collectEvents(
                record -> eventId.toString().equals(text(record, "eventId")),
                2, Duration.ofSeconds(10));
        assertThat(deliveries).hasSize(2);
        awaitCondition(() -> jdbc.sql("""
                SELECT count(*) FROM outbox
                WHERE id = :id AND published_at IS NOT NULL AND attempts >= 2
                """).param("id", eventId).query(Long.class).single() == 1, Duration.ofSeconds(5));

        HttpResponse<String> updated = send("PUT", "/books/" + bookId, """
                {"title":"Redelivery Catalog 2","author":"Ada","isbn":"%s","subject":"Events"}
                """.formatted(isbn), LIBRARIAN_TOKEN);
        assertThat(updated.statusCode()).isEqualTo(200);
        awaitEvent(bookId, "book.updated", Duration.ofSeconds(10));
    }


    @Test
    void verificationConsumerDecodesPublishedEvents() throws Exception {
        String isbn = isbn13(803);
        HttpResponse<String> created = send("POST", "/books", """
                {"title":"Verifier Catalog","author":"Grace","isbn":"%s","subject":"Events"}
                """.formatted(isbn), LIBRARIAN_TOKEN);
        assertThat(created.statusCode()).isEqualTo(201);
        int printed = CatalogEventVerifier.run(new String[]{
                "--bootstrap", bootstrapServers(),
                "--schema-registry", schemaRegistryUrl,
                "--topic", "catalog.events",
                "--count", "1",
                "--timeout-ms", "20000"
        });
        assertThat(printed).isEqualTo(1);
    }

    @Test
    void schemaRegistryEnforcesBackwardCompatibility() throws Exception {
        awaitSchemaRegistry();
        SchemaRegistryClient client = new SchemaRegistryClient(schemaRegistryUrl, json);
        int id = client.register("catalog.events-value", eventSchema.schemaJson());
        assertThat(id).isPositive();
        assertThat(client.compatibility("catalog.events-value")).isEqualTo("BACKWARD");
        assertThat(client.isCompatible("catalog.events-value", eventSchema.schemaJson())).isTrue();

        ObjectNode schemaNode = (ObjectNode) json.readTree(eventSchema.schemaJson());
        ArrayNode fields = (ArrayNode) schemaNode.get("fields");
        fields.add(json.createObjectNode().put("name", "breakingRequiredField").put("type", "string"));
        String incompatible = json.writeValueAsString(schemaNode);

        assertThat(client.isCompatible("catalog.events-value", incompatible)).isFalse();
        SchemaRegistryClient rejecting = new SchemaRegistryClient(schemaRegistryUrl, json);
        assertThatThrownBy(() -> rejecting.register("catalog.events-value", incompatible))
                .isInstanceOf(EventBackendException.class)
                .hasMessageContaining("rejected");
        assertThat(client.fetchSchema(id).toString()).isEqualTo(eventSchema.schema().toString());
    }

    @Test
    void openApiDocumentationIsPublishedAs31() throws Exception {
        HttpResponse<String> response = get("/v3/api-docs");

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode doc = parse(response);
        assertThat(doc.path("openapi").asText()).startsWith("3.1");
        assertThat(doc.path("paths").has("/books")).isTrue();
    }

    @Test
    void grpcReserveAndReleaseCopiesUpdateStockCacheAndOutbox() throws Exception {
        String bookId = createBookForMedia(isbn13(961), "gRPC Inventory One");
        JsonNode created = parse(get("/books/" + bookId));
        List<String> copyIds = new ArrayList<>();
        created.path("copies").forEach(copy -> copyIds.add(copy.path("id").asText()));
        assertThat(copyIds).hasSize(3);

        // Prime both cache entries so the post-reservation reads prove invalidation.
        assertThat(parse(get("/books/" + bookId)).path("availableCopies").asInt()).isEqualTo(3);
        assertThat(findBook(parse(get("/books")), "gRPC Inventory One").path("availableCopies").asInt())
                .isEqualTo(3);

        ManagedChannel channel = ManagedChannelBuilder.forAddress("localhost", grpcServer.getPort())
                .usePlaintext()
                .build();
        try {
            CatalogInventoryGrpc.CatalogInventoryBlockingStub stub =
                    CatalogInventoryGrpc.newBlockingStub(channel);

            ReserveCopiesResponse reserved = stub.reserveCopies(ReserveCopiesRequest.newBuilder()
                    .setBookId(bookId)
                    .setCount(2)
                    .build());
            assertThat(reserved.getCopyIdsList()).hasSize(2);
            assertThat(copyIds).containsAll(reserved.getCopyIdsList());
            String copy1 = reserved.getCopyIds(0);
            String copy2 = reserved.getCopyIds(1);

            JsonNode afterReserve = parse(get("/books/" + bookId));
            assertThat(afterReserve.path("availableCopies").asInt()).isEqualTo(1);
            assertThat(findBook(parse(get("/books")), "gRPC Inventory One").path("availableCopies").asInt())
                    .isEqualTo(1);
            assertCopyAvailable(afterReserve, copy1, false);
            assertCopyAvailable(afterReserve, copy2, false);
            assertThat(countCopyUpdatedOutbox(copy1)).isEqualTo(1);
            assertThat(countCopyUpdatedOutbox(copy2)).isEqualTo(1);

            // Insufficient stock fails atomically without changing availability.
            assertThatThrownBy(() -> stub.reserveCopies(ReserveCopiesRequest.newBuilder()
                    .setBookId(bookId)
                    .setCount(2)
                    .build()))
                    .isInstanceOf(StatusRuntimeException.class)
                    .satisfies(error -> assertThat(((StatusRuntimeException) error).getStatus().getCode())
                            .isEqualTo(Status.Code.FAILED_PRECONDITION));
            assertThat(parse(get("/books/" + bookId)).path("availableCopies").asInt()).isEqualTo(1);

            assertThatThrownBy(() -> stub.reserveCopies(ReserveCopiesRequest.newBuilder()
                    .setBookId(bookId)
                    .setCount(0)
                    .build()))
                    .isInstanceOf(StatusRuntimeException.class)
                    .satisfies(error -> assertThat(((StatusRuntimeException) error).getStatus().getCode())
                            .isEqualTo(Status.Code.INVALID_ARGUMENT));
            assertThatThrownBy(() -> stub.reserveCopies(ReserveCopiesRequest.newBuilder()
                    .setBookId("not-a-uuid")
                    .setCount(1)
                    .build()))
                    .isInstanceOf(StatusRuntimeException.class)
                    .satisfies(error -> assertThat(((StatusRuntimeException) error).getStatus().getCode())
                            .isEqualTo(Status.Code.INVALID_ARGUMENT));
            assertThatThrownBy(() -> stub.reserveCopies(ReserveCopiesRequest.newBuilder()
                    .setBookId(UUID.randomUUID().toString())
                    .setCount(1)
                    .build()))
                    .isInstanceOf(StatusRuntimeException.class)
                    .satisfies(error -> assertThat(((StatusRuntimeException) error).getStatus().getCode())
                            .isEqualTo(Status.Code.NOT_FOUND));

            ReleaseCopiesResponse released = stub.releaseCopies(ReleaseCopiesRequest.newBuilder()
                    .setBookId(bookId)
                    .addCopyIds(copy1)
                    .build());
            assertThat(released.getReleased()).isEqualTo(1);
            JsonNode afterRelease = parse(get("/books/" + bookId));
            assertThat(afterRelease.path("availableCopies").asInt()).isEqualTo(2);
            assertThat(findBook(parse(get("/books")), "gRPC Inventory One").path("availableCopies").asInt())
                    .isEqualTo(2);
            assertCopyAvailable(afterRelease, copy1, true);
            assertThat(countCopyUpdatedOutbox(copy1)).isEqualTo(2);

            // Releasing an already-available or unknown copy is idempotent.
            assertThat(stub.releaseCopies(ReleaseCopiesRequest.newBuilder()
                    .setBookId(bookId)
                    .addCopyIds(copy1)
                    .addCopyIds(UUID.randomUUID().toString())
                    .build()).getReleased()).isZero();
            assertThat(stub.releaseCopies(ReleaseCopiesRequest.newBuilder()
                    .setBookId(bookId)
                    .build()).getReleased()).isZero();
            assertThat(stub.releaseCopies(ReleaseCopiesRequest.newBuilder()
                    .setBookId(bookId)
                    .addCopyIds(copy2)
                    .build()).getReleased()).isEqualTo(1);
            assertThat(parse(get("/books/" + bookId)).path("availableCopies").asInt()).isEqualTo(3);

            assertThatThrownBy(() -> stub.releaseCopies(ReleaseCopiesRequest.newBuilder()
                    .setBookId(UUID.randomUUID().toString())
                    .addCopyIds(copy1)
                    .build()))
                    .isInstanceOf(StatusRuntimeException.class)
                    .satisfies(error -> assertThat(((StatusRuntimeException) error).getStatus().getCode())
                            .isEqualTo(Status.Code.NOT_FOUND));
            assertThatThrownBy(() -> stub.releaseCopies(ReleaseCopiesRequest.newBuilder()
                    .setBookId(bookId)
                    .addCopyIds("not-a-uuid")
                    .build()))
                    .isInstanceOf(StatusRuntimeException.class)
                    .satisfies(error -> assertThat(((StatusRuntimeException) error).getStatus().getCode())
                            .isEqualTo(Status.Code.INVALID_ARGUMENT));
            assertThatThrownBy(() -> stub.releaseCopies(ReleaseCopiesRequest.newBuilder()
                    .setBookId("not-a-uuid")
                    .build()))
                    .isInstanceOf(StatusRuntimeException.class)
                    .satisfies(error -> assertThat(((StatusRuntimeException) error).getStatus().getCode())
                            .isEqualTo(Status.Code.INVALID_ARGUMENT));
        } finally {
            channel.shutdownNow();
        }
    }

    @Test
    void grpcServerExposesHealthAndReflection() throws Exception {
        ManagedChannel channel = ManagedChannelBuilder.forAddress("localhost", grpcServer.getPort())
                .usePlaintext()
                .build();
        try {
            HealthGrpc.HealthBlockingStub health = HealthGrpc.newBlockingStub(channel);
            HealthCheckResponse overall = health.check(HealthCheckRequest.newBuilder().build());
            assertThat(overall.getStatus()).isEqualTo(HealthCheckResponse.ServingStatus.SERVING);
            HealthCheckResponse service = health.check(HealthCheckRequest.newBuilder()
                    .setService(CatalogInventoryGrpc.SERVICE_NAME)
                    .build());
            assertThat(service.getStatus()).isEqualTo(HealthCheckResponse.ServingStatus.SERVING);
            assertThat(grpcServer.getPort()).isPositive();
            assertThat(grpcServer.isRunning()).isTrue();
        } finally {
            channel.shutdownNow();
        }
    }

    private static void assertCopyAvailable(JsonNode detail, String copyId, boolean expected) {
        for (JsonNode copy : detail.path("copies")) {
            if (copyId.equals(copy.path("id").asText())) {
                assertThat(copy.path("available").asBoolean()).isEqualTo(expected);
                return;
            }
        }
        throw new AssertionError("Copy not found in detail: " + copyId);
    }

    private long countCopyUpdatedOutbox(String copyId) {
        return jdbc.sql("""
                SELECT count(*) FROM outbox
                WHERE event_type = 'copy.updated' AND payload LIKE :needle
                """).param("needle", "%" + copyId + "%").query(Long.class).single();
    }


    private GenericRecord awaitEvent(String bookId, String eventType, Duration timeout) throws Exception {
        return awaitEvent(record -> {
            GenericRecord payload = payload(record);
            return bookId.equals(text(payload, "bookId"))
                    && eventType.equals(text(payload, "eventType"));
        }, timeout);
    }

    private GenericRecord awaitEventForCopy(String bookId, String copyId, String eventType,
                                            Duration timeout) throws Exception {
        return awaitEvent(record -> {
            GenericRecord payload = payload(record);
            return bookId.equals(text(payload, "bookId"))
                    && copyId.equals(text(payload, "copyId"))
                    && eventType.equals(text(payload, "eventType"));
        }, timeout);
    }

    private GenericRecord awaitEvent(Predicate<GenericRecord> matcher, Duration timeout) throws Exception {
        List<GenericRecord> found = collectEvents(matcher, 1, timeout);
        if (found.isEmpty()) {
            throw new AssertionError("Expected catalog event was not observed within " + timeout);
        }
        return found.get(0);
    }

    private List<GenericRecord> collectEvents(Predicate<GenericRecord> matcher, int expected,
                                              Duration timeout) throws Exception {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers());
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "catalog-test-" + UUID.randomUUID());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        SchemaRegistryClient reader = new SchemaRegistryClient(schemaRegistryUrl, json);
        List<GenericRecord> found = new ArrayList<>();
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(properties)) {
            List<TopicPartition> partitions = consumer.partitionsFor("catalog.events").stream()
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

    private static void awaitCondition(Supplier<Boolean> condition, Duration timeout) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            if (Boolean.TRUE.equals(condition.get())) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Condition not met within " + timeout);
    }

    private static GenericRecord payload(GenericRecord event) {
        return (GenericRecord) event.get("payload");
    }

    private static String text(GenericRecord record, String field) {
        Object value = record.get(field);
        return value == null ? null : value.toString();
    }

    private JsonNode findBook(JsonNode books, String title) {
        for (JsonNode book : books) {
            if (title.equals(book.path("title").asText())) {
                return book;
            }
        }
        throw new AssertionError("Book not found in catalog: " + title);
    }

    private static String token(String username, List<String> roles) {
        JWTClaimsSet claims = baseClaims(username)
                .claim("realm_access", Map.of("roles", roles))
                .build();
        return sign(claims, SIGNING_KEYS);
    }

    private static String signedToken(KeyPair keys, String username, List<String> roles) {
        JWTClaimsSet claims = baseClaims(username)
                .claim("realm_access", Map.of("roles", roles))
                .build();
        return sign(claims, keys);
    }

    private static String tokenWithoutRealmAccess(String username) {
        return sign(baseClaims(username).build(), SIGNING_KEYS);
    }

    private static String expiredToken(String username, List<String> roles) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(TEST_ISSUER)
                .subject(username)
                .issueTime(Date.from(now.minusSeconds(600)))
                .expirationTime(Date.from(now.minusSeconds(60)))
                .claim("realm_access", Map.of("roles", roles))
                .build();
        return sign(claims, SIGNING_KEYS);
    }

    private static JWTClaimsSet.Builder baseClaims(String username) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer(TEST_ISSUER)
                .subject(username)
                .claim("preferred_username", username)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)));
    }

    private static String sign(JWTClaimsSet claims, KeyPair keys) {
        try {
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(TEST_KEY_ID).build();
            SignedJWT jwt = new SignedJWT(header, claims);
            jwt.sign(new RSASSASigner((RSAPrivateKey) keys.getPrivate()));
            return jwt.serialize();
        } catch (Exception error) {
            throw new IllegalStateException("Unable to sign test JWT", error);
        }
    }

    private static KeyPair generateRsaKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception error) {
            throw new IllegalStateException("Unable to generate test RSA key pair", error);
        }
    }

    private static HttpServer startJwksServer() {
        try {
            RSAPublicKey publicKey = (RSAPublicKey) SIGNING_KEYS.getPublic();
            Map<String, Object> jwk = Map.of(
                    "kty", "RSA",
                    "kid", TEST_KEY_ID,
                    "use", "sig",
                    "alg", "RS256",
                    "n", base64Url(publicKey.getModulus()),
                    "e", base64Url(publicKey.getPublicExponent()));
            byte[] body = new ObjectMapper()
                    .writeValueAsString(Map.of("keys", List.of(jwk)))
                    .getBytes(StandardCharsets.UTF_8);
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/certs", exchange -> {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return server;
        } catch (Exception error) {
            throw new IllegalStateException("Unable to start test JWKS server", error);
        }
    }

    private static String base64Url(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            bytes = Arrays.copyOfRange(bytes, 1, bytes.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String isbn13(long seed) {
        String base = "978" + String.format("%09d", Math.floorMod(seed, 1_000_000_000L));
        int sum = 0;
        for (int i = 0; i < 12; i++) {
            sum += (base.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        }
        int check = (10 - (sum % 10)) % 10;
        return base + check;
    }
}
