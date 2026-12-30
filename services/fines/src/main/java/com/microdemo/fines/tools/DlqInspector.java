package com.microdemo.fines.tools;

import com.microdemo.fines.events.CirculationEvent;
import com.microdemo.fines.events.CirculationEventSchema;
import com.microdemo.fines.events.SchemaRegistryClient;
import jakarta.annotation.Nullable;
import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * DLQ inspection/replay CLI: consumes circulation.events.dlq from the start,
 * prints each message's headers and decoded payload (or base64 when
 * undecodable) as JSON. With --replay it republishes each DLQ record to its
 * original topic (or --target-topic) preserving headers for reprocessing.
 */
public final class DlqInspector {

    private DlqInspector() {
    }

    public static void main(String[] args) {
        int processed = run(args);
        if (processed == 0) {
            System.err.println("No DLQ messages found");
            System.exit(1);
        }
    }

    public static int run(String[] args) {
        boolean replay = false;
        Map<String, String> options = new LinkedHashMap<>();
        for (int index = 0; index < args.length; index++) {
            String argument = args[index];
            if ("--replay".equals(argument)) {
                replay = true;
                continue;
            }
            if (!argument.startsWith("--")) {
                throw new IllegalArgumentException("Expected --key value arguments, got: " + argument);
            }
            String key = argument.substring(2);
            if (key.contains("=")) {
                int separator = key.indexOf('=');
                options.put(key.substring(0, separator), key.substring(separator + 1));
            } else {
                if (index + 1 >= args.length) {
                    throw new IllegalArgumentException("Missing value for " + argument);
                }
                options.put(key, args[++index]);
            }
        }
        String bootstrap = options.getOrDefault("bootstrap", "localhost:9092");
        String topic = options.getOrDefault("topic", "circulation.events.dlq");
        String targetTopic = options.get("target-topic");
        String registryUrl = options.get("schema-registry");
        int count = Integer.parseInt(options.getOrDefault("count", "20"));
        long timeoutMs = Long.parseLong(options.getOrDefault("timeout-ms", "5000"));

        ObjectMapper json = new ObjectMapper();
        CirculationEventSchema codec = new CirculationEventSchema();
        SchemaRegistryClient registry = registryUrl == null
                ? null
                : new SchemaRegistryClient(registryUrl, json);

        Map<String, Object> consumerProps = new LinkedHashMap<>();
        consumerProps.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        consumerProps.put(ConsumerConfig.GROUP_ID_CONFIG, "fines-dlq-inspector-" + UUID.randomUUID());
        consumerProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        consumerProps.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        consumerProps.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        consumerProps.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());

        Map<String, Object> producerProps = new LinkedHashMap<>();
        producerProps.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        producerProps.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        producerProps.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        producerProps.put(ProducerConfig.ACKS_CONFIG, "all");

        int processed = 0;
        long deadline = System.currentTimeMillis() + timeoutMs;
        KafkaProducer<String, byte[]> producer = replay ? new KafkaProducer<>(producerProps) : null;
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(consumerProps)) {
            List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                    .map(info -> new TopicPartition(info.topic(), info.partition()))
                    .toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            while (processed < count && System.currentTimeMillis() < deadline) {
                ConsumerRecords<String, byte[]> records = consumer.poll(Duration.ofMillis(500));
                for (ConsumerRecord<String, byte[]> record : records) {
                    if (processed >= count) {
                        break;
                    }
                    Map<String, String> headers = headers(record);
                    Map<String, Object> output = new LinkedHashMap<>();
                    output.put("topic", record.topic());
                    output.put("partition", record.partition());
                    output.put("offset", record.offset());
                    output.put("key", record.key());
                    output.put("headers", headers);
                    output.put("payload", decodePayload(record.value(), codec, registry));
                    if (producer != null) {
                        String destination = targetTopic != null
                                ? targetTopic
                                : headers.getOrDefault("original-topic", "circulation.events");
                        RecordHeaders replayHeaders = new RecordHeaders();
                        record.headers().forEach(header -> replayHeaders.add(header.key(), header.value()));
                        replayHeaders.add("replayed-from-dlq",
                                "true".getBytes(StandardCharsets.UTF_8));
                        try {
                            producer.send(new ProducerRecord<>(destination, null, record.key(),
                                    record.value(), replayHeaders)).get(10, TimeUnit.SECONDS);
                        } catch (Exception error) {
                            throw new IllegalStateException("Replay failed: " + error.getMessage(), error);
                        }
                        output.put("replayedTo", destination);
                    }
                    System.out.println(json.writeValueAsString(output));
                    processed++;
                }
            }
        } finally {
            if (producer != null) {
                producer.close(Duration.ofSeconds(2));
            }
        }
        return processed;
    }

    private static Map<String, String> headers(ConsumerRecord<String, byte[]> record) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (Header header : record.headers()) {
            headers.put(header.key(), header.value() == null
                    ? null
                    : new String(header.value(), StandardCharsets.UTF_8));
        }
        return headers;
    }

    private static Object decodePayload(@Nullable byte[] value, CirculationEventSchema codec,
                                        @Nullable SchemaRegistryClient registry) {
        if (value == null) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        if (registry != null) {
            try {
                CirculationEvent event = codec.decode(value, registry::fetchSchema);
                Map<String, Object> decoded = new LinkedHashMap<>();
                decoded.put("eventId", event.eventId());
                decoded.put("eventType", event.eventType());
                decoded.put("loanId", event.loanId());
                decoded.put("memberId", event.memberId());
                decoded.put("bookId", event.bookId());
                decoded.put("copyId", event.copyId());
                decoded.put("status", event.status());
                decoded.put("dueAt", event.dueAt());
                decoded.put("returnedAt", event.returnedAt());
                payload.put("decoded", decoded);
                return payload;
            } catch (RuntimeException error) {
                payload.put("decodeError", error.getMessage());
            }
        }
        payload.put("base64", Base64.getEncoder().encodeToString(value));
        return payload;
    }

    @SuppressWarnings("unused")
    private static Map<String, Object> toMap(GenericRecord record) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (var field : record.getSchema().getFields()) {
            map.put(field.name(), record.get(field.name()));
        }
        return map;
    }
}
