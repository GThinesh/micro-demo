package com.microdemo.catalog;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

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
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class CatalogApiIntegrationTest {

    private static final String CLEAN_CODE_ID = "11111111-1111-1111-1111-111111111111";
    private static final String LIBRARY_BOOK_ID = "44444444-4444-4444-4444-444444444444";
    private static final String TEST_ISSUER = "http://localhost:8000/auth/realms/library";
    private static final String TEST_KEY_ID = "catalog-test-signing-key";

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

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> "http://127.0.0.1:" + JWKS_SERVER.getAddress().getPort() + "/certs");
    }

    @LocalServerPort
    int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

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
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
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
