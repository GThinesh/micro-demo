package com.microdemo.circulation.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Small Redis distributed lock used to serialize hold placement per book.
 * Acquire is SET NX PX with a random token; release is a compare-and-delete
 * Lua script so a lock is never released by a different owner.
 */
@Component
public class RedisLock {

    private static final Logger log = LoggerFactory.getLogger(RedisLock.class);
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;

    public RedisLock(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public <T> T withLock(String key, Duration ttl, Duration wait, Supplier<T> action) {
        String token = UUID.randomUUID().toString();
        long deadline = System.nanoTime() + wait.toNanos();
        while (true) {
            boolean acquired;
            try {
                acquired = Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, token, ttl));
            } catch (RuntimeException error) {
                throw new HoldLockException("Redis lock unavailable: " + error.getMessage(), error);
            }
            if (acquired) {
                try {
                    return action.get();
                } finally {
                    release(key, token);
                }
            }
            if (System.nanoTime() >= deadline) {
                throw new HoldLockException("Timed out waiting for hold lock " + key, null);
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new HoldLockException("Interrupted while waiting for hold lock " + key, error);
            }
        }
    }

    private void release(String key, String token) {
        try {
            redis.execute(RELEASE_SCRIPT, List.of(key), token);
        } catch (RuntimeException error) {
            log.warn("Could not release hold lock {}: {}", key, error.getMessage());
        }
    }

    public static class HoldLockException extends RuntimeException {
        public HoldLockException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
