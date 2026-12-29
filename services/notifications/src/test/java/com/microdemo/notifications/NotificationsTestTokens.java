package com.microdemo.notifications;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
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

/**
 * Ephemeral RS256 signing key, local JWKS endpoint and tokens for exercising
 * the real Spring Security resource-server filter chain.
 */
final class NotificationsTestTokens {

    static final String ISSUER = "http://localhost:8000/auth/realms/library";
    private static final String KEY_ID = "notifications-test-signing-key";
    private static final KeyPair SIGNING_KEYS = generateRsaKeyPair();
    private static final KeyPair UNTRUSTED_KEYS = generateRsaKeyPair();
    private static final HttpServer JWKS_SERVER = startJwksServer();

    private NotificationsTestTokens() {
    }

    static String jwksUri() {
        return "http://127.0.0.1:" + JWKS_SERVER.getAddress().getPort() + "/certs";
    }

    static String memberToken(String username) {
        return token(username, List.of("member"));
    }

    static String librarianToken() {
        return token("librarian1", List.of("librarian"));
    }

    static String adminToken() {
        return token("admin1", List.of("admin"));
    }

    static String tokenWithoutRealmAccess() {
        return sign(baseClaims("guest").build(), SIGNING_KEYS);
    }

    static String token(String username, List<String> roles) {
        JWTClaimsSet claims = baseClaims(username)
                .claim("realm_access", Map.of("roles", roles))
                .build();
        return sign(claims, SIGNING_KEYS);
    }

    static String untrustedToken(String username, List<String> roles) {
        JWTClaimsSet claims = baseClaims(username)
                .claim("realm_access", Map.of("roles", roles))
                .build();
        return sign(claims, UNTRUSTED_KEYS);
    }

    static String expiredToken(String username, List<String> roles) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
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
                .issuer(ISSUER)
                .subject(username)
                .claim("preferred_username", username)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)));
    }

    private static String sign(JWTClaimsSet claims, KeyPair keys) {
        try {
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY_ID).build();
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
                    "kid", KEY_ID,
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
}
