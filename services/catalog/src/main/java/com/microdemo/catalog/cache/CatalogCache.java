package com.microdemo.catalog.cache;

import com.microdemo.catalog.api.BookDetailResponse;
import com.microdemo.catalog.api.BookSummaryResponse;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Cache-aside store for catalog reads backed by Redis.
 *
 * <p>Keys are {@code catalog:books:list} and {@code catalog:books:detail:<id>};
 * entries expire after {@code catalog.cache.ttl-seconds}. Lookups increment
 * {@code catalog.cache.gets{result=hit|miss}}; Redis failures increment
 * {@code catalog.cache.errors} and fall back to PostgreSQL.
 */
@Component
public class CatalogCache {

    private static final Logger log = LoggerFactory.getLogger(CatalogCache.class);
    static final String LIST_KEY = "catalog:books:list";
    static final String DETAIL_KEY_PREFIX = "catalog:books:detail:";

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final JavaType summaryListType;
    private final JavaType detailType;
    private final Duration ttl;
    private final Counter hits;
    private final Counter misses;
    private final Counter errors;

    public CatalogCache(StringRedisTemplate redis, ObjectMapper json,
                        @Value("${catalog.cache.ttl-seconds:60}") long ttlSeconds,
                        MeterRegistry registry) {
        this.redis = redis;
        this.json = json;
        this.summaryListType = json.getTypeFactory()
                .constructCollectionType(List.class, BookSummaryResponse.class);
        this.detailType = json.constructType(BookDetailResponse.class);
        this.ttl = Duration.ofSeconds(ttlSeconds);
        this.hits = Counter.builder("catalog.cache.gets")
                .description("Catalog read cache lookups by result")
                .tag("result", "hit")
                .register(registry);
        this.misses = Counter.builder("catalog.cache.gets")
                .description("Catalog read cache lookups by result")
                .tag("result", "miss")
                .register(registry);
        this.errors = Counter.builder("catalog.cache.errors")
                .description("Redis cache operations that failed and fell back to PostgreSQL")
                .register(registry);
    }

    public Optional<List<BookSummaryResponse>> listBooks() {
        return read(LIST_KEY, summaryListType);
    }

    public void putListBooks(List<BookSummaryResponse> books) {
        write(LIST_KEY, books);
    }

    public Optional<BookDetailResponse> bookDetail(UUID id) {
        return read(detailKey(id), detailType);
    }

    public void putBookDetail(UUID id, BookDetailResponse book) {
        write(detailKey(id), book);
    }

    public void invalidateList() {
        delete(LIST_KEY);
    }

    public void invalidateBook(UUID id) {
        delete(detailKey(id), LIST_KEY);
    }

    private static String detailKey(UUID id) {
        return DETAIL_KEY_PREFIX + id;
    }

    private <T> Optional<T> read(String key, JavaType type) {
        try {
            String cached = redis.opsForValue().get(key);
            if (cached == null) {
                misses.increment();
                return Optional.empty();
            }
            T value = json.readValue(cached, type);
            hits.increment();
            return Optional.ofNullable(value);
        } catch (RuntimeException error) {
            errors.increment();
            misses.increment();
            log.debug("Catalog cache read failed for {}: {}", key, error.toString());
            return Optional.empty();
        }
    }

    private void write(String key, Object value) {
        try {
            redis.opsForValue().set(key, json.writeValueAsString(value), ttl);
        } catch (RuntimeException error) {
            errors.increment();
            log.debug("Catalog cache write failed for {}: {}", key, error.toString());
        }
    }

    private void delete(String... keys) {
        try {
            redis.delete(List.of(keys));
        } catch (RuntimeException error) {
            errors.increment();
            log.debug("Catalog cache invalidation failed for {}: {}", List.of(keys), error.toString());
        }
    }
}
