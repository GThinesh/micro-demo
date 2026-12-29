package com.microdemo.circulation.tools;

import com.microdemo.circulation.events.CirculationEventSchema;
import com.microdemo.circulation.events.SchemaRegistryClient;
import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Small verification consumer: reads circulation.events from the beginning,
 * decodes schema-registry-framed Avro records and prints each event as JSON.
 */
public final class CirculationEventVerifier {

    private CirculationEventVerifier() {
    }

    public static void main(String[] args) {
        int printed = run(args);
        if (printed == 0) {
            System.err.println("No circulation events found at " + Instant.now());
            System.exit(1);
        }
    }

    public static int run(String[] args) {
        Map<String, String> options = parseArguments(args);
        String bootstrap = options.getOrDefault("bootstrap", "localhost:9092");
        String registryUrl = options.getOrDefault("schema-registry", "http://localhost:8081");
        String topic = options.getOrDefault("topic", "circulation.events");
        int count = Integer.parseInt(options.getOrDefault("count", "10"));
        long timeoutMs = Long.parseLong(options.getOrDefault("timeout-ms", "6000"));

        ObjectMapper json = new ObjectMapper();
        CirculationEventSchema codec = new CirculationEventSchema();
        SchemaRegistryClient registry = new SchemaRegistryClient(registryUrl, json);

        Map<String, Object> consumerProps = new LinkedHashMap<>();
        consumerProps.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        consumerProps.put(ConsumerConfig.GROUP_ID_CONFIG, "circulation-event-verifier-" + UUID.randomUUID());
        consumerProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        consumerProps.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        consumerProps.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        consumerProps.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());

        int printed = 0;
        long deadline = System.currentTimeMillis() + timeoutMs;
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(consumerProps)) {
            List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                    .map(info -> new TopicPartition(info.topic(), info.partition()))
                    .toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            while (printed < count && System.currentTimeMillis() < deadline) {
                ConsumerRecords<String, byte[]> records = consumer.poll(Duration.ofMillis(500));
                for (ConsumerRecord<String, byte[]> record : records) {
                    if (printed >= count) {
                        break;
                    }
                    CirculationEventSchema.DecodedEvent decoded =
                            codec.decode(record.value(), registry::fetchSchema);
                    Map<String, Object> event = new LinkedHashMap<>();
                    event.put("topic", record.topic());
                    event.put("partition", record.partition());
                    event.put("offset", record.offset());
                    event.put("schemaId", decoded.schemaId());
                    event.put("event", toMap(decoded.record()));
                    System.out.println(json.writeValueAsString(event));
                    printed++;
                }
            }
        }
        return printed;
    }

    private static Map<String, String> parseArguments(String[] args) {
        Map<String, String> options = new LinkedHashMap<>();
        for (int index = 0; index < args.length; index++) {
            String argument = args[index];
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
        return options;
    }

    private static Object toMap(Object value) {
        if (value instanceof GenericRecord record) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (var field : record.getSchema().getFields()) {
                map.put(field.name(), toMap(record.get(field.name())));
            }
            return map;
        }
        if (value instanceof CharSequence text) {
            return text.toString();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> converted = new LinkedHashMap<>();
            map.forEach((key, entry) -> converted.put(String.valueOf(key), toMap(entry)));
            return converted;
        }
        if (value instanceof Iterable<?> iterable) {
            java.util.List<Object> converted = new java.util.ArrayList<>();
            iterable.forEach(entry -> converted.add(toMap(entry)));
            return converted;
        }
        return value;
    }
}
