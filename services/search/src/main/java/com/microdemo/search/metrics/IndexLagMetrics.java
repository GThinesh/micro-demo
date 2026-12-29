package com.microdemo.search.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Exposes search index lag as Micrometer gauges:
 * - search.events.produced: sum of latest (end) offsets across catalog.events partitions
 * - search.events.consumed: sum of committed offsets for the search consumer group
 * - search.index.lag: produced - consumed (unconsumed catalog.events records)
 * Values are refreshed on a fixed schedule via the Kafka AdminClient.
 */
@Component
public class IndexLagMetrics {

    private static final Logger log = LoggerFactory.getLogger(IndexLagMetrics.class);
    private static final long ADMIN_TIMEOUT_SECONDS = 5;

    private final AdminClient admin;
    private final String topic;
    private final String groupId;
    private final AtomicLong produced = new AtomicLong();
    private final AtomicLong consumed = new AtomicLong();
    private final AtomicLong lag = new AtomicLong();

    public IndexLagMetrics(
            @Value("${search.events.kafka-bootstrap-servers}") String bootstrapServers,
            @Value("${search.events.topic}") String topic,
            @Value("${search.events.group-id}") String groupId,
            MeterRegistry registry) {
        this.topic = topic;
        this.groupId = groupId;
        Map<String, Object> properties = new HashMap<>();
        properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(AdminClientConfig.CLIENT_ID_CONFIG, "search-lag-metrics");
        properties.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 5000);
        properties.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 5000);
        this.admin = AdminClient.create(properties);

        Gauge.builder("search.index.lag", lag, AtomicLong::get)
                .description("catalog.events records produced (topic end offsets) minus consumed "
                        + "(committed offsets) by the search indexer group")
                .register(registry);
        Gauge.builder("search.events.produced", produced, AtomicLong::get)
                .description("catalog.events records produced (sum of partition end offsets)")
                .register(registry);
        Gauge.builder("search.events.consumed", consumed, AtomicLong::get)
                .description("catalog.events records consumed (committed offsets of the search indexer group)")
                .register(registry);
    }

    @Scheduled(fixedDelayString = "${search.lag.refresh-interval-ms:2000}")
    public void refresh() {
        try {
            Map<String, TopicDescription> descriptions = admin.describeTopics(List.of(topic))
                    .allTopicNames()
                    .get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            TopicDescription description = descriptions.get(topic);
            if (description == null) {
                reset();
                return;
            }
            Map<TopicPartition, OffsetSpec> latestRequests = new HashMap<>();
            for (TopicPartitionInfo partition : description.partitions()) {
                latestRequests.put(new TopicPartition(topic, partition.partition()), OffsetSpec.latest());
            }
            Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> endOffsets = admin
                    .listOffsets(latestRequests)
                    .all()
                    .get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            long producedTotal = 0;
            for (ListOffsetsResult.ListOffsetsResultInfo info : endOffsets.values()) {
                producedTotal += Math.max(0, info.offset());
            }
            Map<TopicPartition, org.apache.kafka.clients.consumer.OffsetAndMetadata> committed = committedOffsets();
            long consumedTotal = 0;
            for (TopicPartition partition : latestRequests.keySet()) {
                var metadata = committed.get(partition);
                if (metadata != null && metadata.offset() > 0) {
                    consumedTotal += metadata.offset();
                }
            }
            consumedTotal = Math.min(consumedTotal, producedTotal);
            produced.set(producedTotal);
            consumed.set(consumedTotal);
            lag.set(Math.max(0, producedTotal - consumedTotal));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        } catch (Exception error) {
            log.debug("Unable to refresh search index lag metric: {}", error.toString());
        }
    }

    private Map<TopicPartition, org.apache.kafka.clients.consumer.OffsetAndMetadata> committedOffsets() {
        try {
            Map<TopicPartition, org.apache.kafka.clients.consumer.OffsetAndMetadata> offsets = admin
                    .listConsumerGroupOffsets(groupId)
                    .partitionsToOffsetAndMetadata()
                    .get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return offsets == null ? Map.of() : offsets;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return Map.of();
        } catch (ExecutionException | java.util.concurrent.TimeoutException error) {
            // Group has not committed yet (or does not exist): treat as zero consumed.
            return Map.of();
        }
    }

    private void reset() {
        produced.set(0);
        consumed.set(0);
        lag.set(0);
    }

    @PreDestroy
    void close() {
        admin.close(Duration.ofSeconds(2));
    }
}
