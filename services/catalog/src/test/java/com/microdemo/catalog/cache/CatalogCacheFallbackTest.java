package com.microdemo.catalog.cache;

import com.microdemo.catalog.api.BookDetailResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogCacheFallbackTest {

    @Test
    void redisUnavailableDegradesToMissesWithoutThrowing() throws Exception {
        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            unusedPort = socket.getLocalPort();
        }
        LettuceConnectionFactory factory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration("127.0.0.1", unusedPort),
                LettuceClientConfiguration.builder()
                        .commandTimeout(Duration.ofMillis(200))
                        .shutdownTimeout(Duration.ofMillis(100))
                        .build());
        factory.afterPropertiesSet();
        StringRedisTemplate template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        try {
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            CatalogCache cache = new CatalogCache(template, new ObjectMapper(), 60, registry);
            UUID id = UUID.randomUUID();

            assertThat(cache.listBooks()).isEmpty();
            assertThat(cache.bookDetail(id)).isEmpty();
            cache.putListBooks(List.of());
            cache.putBookDetail(id, detail(id));
            cache.invalidateList();
            cache.invalidateBook(id);

            assertThat(registry.get("catalog.cache.gets")
                    .tag("result", "miss").counter().count()).isEqualTo(2.0);
            assertThat(registry.get("catalog.cache.gets")
                    .tag("result", "hit").counter().count()).isZero();
            assertThat(registry.get("catalog.cache.errors").counter().count()).isEqualTo(6.0);
        } finally {
            factory.destroy();
        }
    }

    private static BookDetailResponse detail(UUID id) {
        Instant now = Instant.now();
        return new BookDetailResponse(id, "Title", "Author", "9780132350884", "Subject",
                null, null, null, 0, 0, List.of(), now, now);
    }
}
