package com.microdemo.bff;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;

/** Ephemeral RS256 keys, JWKS server and tokens for BFF integration tests. */
final class BffTestTokens {

    static final String ISSUER = "http://localhost:8000/auth/realms/library";
    private static final String KEY_ID = "bff-test-key";
    private static final KeyPair KEYS = generate();
    private static final HttpServer JWKS = startJwks();

    private BffTestTokens() {
    }

    static String jwksUri() {
        return "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/certs";
    }

    static String memberToken() {
        return token("member1", List.of("member"));
    }

    static String librarianToken() {
        return token("librarian1", List.of("librarian"));
    }

    static String token(String username, List<String> roles) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject(username)
                .claim("preferred_username", username)
                .claim("realm_access", Map.of("roles", roles))
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .build();
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY_ID).build(), claims);
            jwt.sign(new RSASSASigner((RSAPrivateKey) KEYS.getPrivate()));
            return jwt.serialize();
        } catch (Exception error) {
            throw new IllegalStateException("Unable to sign test JWT", error);
        }
    }

    private static KeyPair generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception error) {
            throw new IllegalStateException("Unable to generate RSA keys", error);
        }
    }

    private static HttpServer startJwks() {
        try {
            RSAPublicKey publicKey = (RSAPublicKey) KEYS.getPublic();
            String modulus = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(publicKey.getModulus().toByteArray());
            String exponent = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(publicKey.getPublicExponent().toByteArray());
            byte[] body = ("{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"" + KEY_ID
                    + "\",\"use\":\"sig\",\"alg\":\"RS256\",\"n\":\"" + modulus + "\",\"e\":\"" + exponent
                    + "\"}]}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/certs", exchange -> {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (Exception error) {
            throw new IllegalStateException("Unable to start JWKS server", error);
        }
    }
}
