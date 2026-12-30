package com.microdemo.circulation.service;

import com.microdemo.circulation.api.ApiException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Command idempotency keyed by (command, actor, Idempotency-Key). The first
 * request claims the key, executes the command and stores the serialized
 * response; a repeat returns the stored outcome without repeating side
 * effects. A failed command releases the key so the caller may retry.
 */
@Service
public class IdempotencyService {

    private static final int MAX_KEY_LENGTH = 128;

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    public IdempotencyService(JdbcClient jdbc, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    public <T> T execute(String command, String actor, String rawKey, int responseStatus,
                         Class<T> responseType, Supplier<T> action) {
        String key = normalize(rawKey);
        if (key == null) {
            return action.get();
        }
        String effectiveActor = actor == null || actor.isBlank() ? "anonymous" : actor;
        Optional<StoredResponse> existing = find(command, effectiveActor, key);
        if (existing.isPresent()) {
            return replay(existing.get(), responseType);
        }
        try {
            jdbc.sql("""
                    INSERT INTO idempotency_key (command, actor, idempotency_key, response_status,
                                                 response_body, created_at)
                    VALUES (:command, :actor, :key, 0, '', :now)
                    """)
                    .param("command", command)
                    .param("actor", effectiveActor)
                    .param("key", key)
                    .param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                    .update();
        } catch (DataIntegrityViolationException race) {
            StoredResponse stored = find(command, effectiveActor, key)
                    .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT,
                            "A command with this Idempotency-Key is already in progress"));
            return replay(stored, responseType);
        }
        try {
            T result = action.get();
            jdbc.sql("""
                    UPDATE idempotency_key
                    SET response_status = :status, response_body = :body
                    WHERE command = :command AND actor = :actor AND idempotency_key = :key
                    """)
                    .param("status", responseStatus)
                    .param("body", json.writeValueAsString(result))
                    .param("command", command)
                    .param("actor", effectiveActor)
                    .param("key", key)
                    .update();
            return result;
        } catch (RuntimeException error) {
            jdbc.sql("""
                    DELETE FROM idempotency_key
                    WHERE command = :command AND actor = :actor AND idempotency_key = :key
                    """)
                    .param("command", command)
                    .param("actor", effectiveActor)
                    .param("key", key)
                    .update();
            throw error;
        }
    }

    private Optional<StoredResponse> find(String command, String actor, String key) {
        return jdbc.sql("""
                SELECT response_status, response_body FROM idempotency_key
                WHERE command = :command AND actor = :actor AND idempotency_key = :key
                """)
                .param("command", command)
                .param("actor", actor)
                .param("key", key)
                .query((rs, rowNum) -> new StoredResponse(rs.getInt("response_status"),
                        rs.getString("response_body")))
                .optional();
    }

    private <T> T replay(StoredResponse stored, Class<T> responseType) {
        if (stored.status() == 0) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "A command with this Idempotency-Key is already in progress");
        }
        try {
            return json.readValue(stored.body(), responseType);
        } catch (RuntimeException error) {
            throw new IllegalStateException("Stored idempotent response is unreadable", error);
        }
    }

    private static String normalize(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String trimmed = rawKey.trim();
        if (trimmed.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Idempotency-Key must not be blank");
        }
        if (trimmed.length() > MAX_KEY_LENGTH) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "Idempotency-Key must be at most " + MAX_KEY_LENGTH + " characters");
        }
        return trimmed;
    }

    private record StoredResponse(int status, String body) {
    }
}
