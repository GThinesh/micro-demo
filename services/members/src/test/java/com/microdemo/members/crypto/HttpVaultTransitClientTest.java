package com.microdemo.members.crypto;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HttpVaultTransitClientTest {

    private final ObjectMapper json = new ObjectMapper();
    private HttpServer server;
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastToken = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String responseBody = "{\"data\":{\"ciphertext\":\"vault:v1:abc\"}}";

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/transit/", exchange -> {
            lastPath.set(exchange.getRequestURI().getPath());
            lastToken.set(exchange.getRequestHeaders().getFirst("X-Vault-Token"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private HttpVaultTransitClient client(String token) {
        return new HttpVaultTransitClient(baseUrl(), token, "members-pii", 1000, json);
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void encryptsAndDecryptsThroughVaultTransitApi() throws Exception {
        HttpVaultTransitClient client = client("s.token");

        assertThat(client.encrypt("a2V5")).isEqualTo("vault:v1:abc");
        assertThat(lastPath.get()).isEqualTo("/v1/transit/encrypt/members-pii");
        assertThat(lastToken.get()).isEqualTo("s.token");
        JsonNode encryptBody = json.readTree(lastBody.get());
        assertThat(encryptBody.path("plaintext").asText()).isEqualTo("a2V5");

        responseBody = "{\"data\":{\"plaintext\":\"a2V5\"}}";
        assertThat(client.decrypt("vault:v1:abc")).isEqualTo("a2V5");
        assertThat(lastPath.get()).isEqualTo("/v1/transit/decrypt/members-pii");
        JsonNode decryptBody = json.readTree(lastBody.get());
        assertThat(decryptBody.path("ciphertext").asText()).isEqualTo("vault:v1:abc");
    }

    @Test
    void mapsVaultErrorsToPiiCryptoException() {
        status = 400;
        responseBody = "{\"errors\":[\"encryption key not found\"]}";

        assertThatThrownBy(() -> client("token").decrypt("vault:v1:abc"))
                .isInstanceOf(PiiCryptoException.class)
                .hasMessageContaining("400");

        status = 200;
        responseBody = "{\"data\":{}}";
        assertThatThrownBy(() -> client("token").encrypt("a2V5"))
                .isInstanceOf(PiiCryptoException.class)
                .hasMessageContaining("ciphertext");
    }

    @Test
    void requiresConfiguredTokenAndReachableVault() throws Exception {
        assertThatThrownBy(() -> client(" ").encrypt("a2V5"))
                .isInstanceOf(PiiCryptoException.class)
                .hasMessageContaining("token");

        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            unusedPort = socket.getLocalPort();
        }
        HttpVaultTransitClient unreachable = new HttpVaultTransitClient(
                "http://127.0.0.1:" + unusedPort, "token", "members-pii", 300, json);
        assertThatThrownBy(() -> unreachable.decrypt("vault:v1:abc"))
                .isInstanceOf(PiiCryptoException.class)
                .hasMessageContaining("request failed");
    }
}
