package com.microdemo.notifications;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.EncoderFactory;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Publishes schema-registry framed Avro fines.events and circulation.events
 * records to Testcontainers Redpanda, mirroring the producers' outbox path.
 */
final class NotificationTestEvents {

    private static final String TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    private static final String FINES_TOPIC = "fines.events";
    private static final String CIRCULATION_TOPIC = "circulation.events";
    private static final String FINES_SUBJECT = "fines.events-value";
    private static final String CIRCULATION_SUBJECT = "circulation.events-value";

    private final String bootstrapServers;
    private final String schemaRegistryUrl;
    private final Schema finesSchema;
    private final Schema circulationSchema;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();
    private volatile int finesSchemaId = -1;
    private volatile int circulationSchemaId = -1;

    NotificationTestEvents(String bootstrapServers, String schemaRegistryUrl) {
        this.bootstrapServers = bootstrapServers;
        this.schemaRegistryUrl = schemaRegistryUrl;
        try {
            this.finesSchema = new Schema.Parser().parse(new ClassPathResource("avro/fine-event.avsc")
                    .getContentAsString(StandardCharsets.UTF_8));
            this.circulationSchema = new Schema.Parser().parse(new ClassPathResource("avro/circulation-event.avsc")
                    .getContentAsString(StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new IllegalStateException("Unable to load Avro contracts", error);
        }
    }

    synchronized int finesSchemaId() throws Exception {
        if (finesSchemaId < 0) {
            finesSchemaId = register(FINES_SUBJECT, "avro/fine-event.avsc");
        }
        return finesSchemaId;
    }

    synchronized int circulationSchemaId() throws Exception {
        if (circulationSchemaId < 0) {
            circulationSchemaId = register(CIRCULATION_SUBJECT, "avro/circulation-event.avsc");
        }
        return circulationSchemaId;
    }

    private int register(String subject, String resource) throws Exception {
        awaitSchemaRegistry();
        String raw = new ClassPathResource(resource).getContentAsString(StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(schemaRegistryUrl + "/subjects/" + subject + "/versions?normalize=false"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        json.writeValueAsString(Map.of("schema", raw, "schemaType", "AVRO"))))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("Schema registration failed (HTTP "
                    + response.statusCode() + "): " + response.body());
        }
        return json.readTree(response.body()).path("id").asInt();
    }

    void publishFineEvent(String eventId, String eventType, UUID memberId, UUID fineId, UUID loanId,
                          UUID bookId, UUID copyId, Long amount, Long outstanding, Integer days,
                          String status) throws Exception {
        Schema payloadSchema = finesSchema.getField("payload").schema();
        GenericRecord payload = new GenericData.Record(payloadSchema);
        payload.put("eventType", eventType);
        payload.put("fineId", fineId == null ? null : fineId.toString());
        payload.put("memberId", memberId == null ? null : memberId.toString());
        payload.put("loanId", loanId == null ? null : loanId.toString());
        payload.put("bookId", bookId == null ? null : bookId.toString());
        payload.put("copyId", copyId == null ? null : copyId.toString());
        payload.put("amount", amount == null ? 0L : amount);
        payload.put("outstanding", outstanding == null ? 0L : outstanding);
        payload.put("currency", "INR");
        payload.put("days", days);
        payload.put("status", status);

        GenericRecord record = new GenericData.Record(finesSchema);
        record.put("eventId", eventId);
        record.put("occurredAt", Instant.now().toString());
        record.put("actor", "member1");
        record.put("correlationId", "corr-" + eventId);
        record.put("traceparent", TRACE);
        record.put("schemaVersion", 1);
        record.put("payload", payload);
        publish(FINES_TOPIC, eventId, encodeFramed(record, finesSchemaId()));
    }

    void publishCirculationEvent(String eventId, String eventType, UUID memberId, UUID loanId,
                                 UUID bookId, UUID copyId, String dueAt, String returnedAt,
                                 String status) throws Exception {
        publishCirculationEvent(eventId, eventType, memberId, loanId, bookId, copyId, dueAt, returnedAt,
                status, null, null);
    }

    void publishHoldEvent(String eventId, String eventType, UUID memberId, UUID holdId,
                          UUID bookId, UUID copyId, String expiresAt, String status) throws Exception {
        publishCirculationEvent(eventId, eventType, memberId, null, bookId, copyId, null, null,
                status, holdId, expiresAt);
    }

    private void publishCirculationEvent(String eventId, String eventType, UUID memberId, UUID loanId,
                                         UUID bookId, UUID copyId, String dueAt, String returnedAt,
                                         String status, UUID holdId, String expiresAt) throws Exception {
        Schema payloadSchema = circulationSchema.getField("payload").schema();
        GenericRecord payload = new GenericData.Record(payloadSchema);
        payload.put("eventType", eventType);
        payload.put("loanId", loanId == null ? null : loanId.toString());
        payload.put("memberId", memberId == null ? null : memberId.toString());
        payload.put("bookId", bookId == null ? null : bookId.toString());
        payload.put("copyId", copyId == null ? null : copyId.toString());
        payload.put("sagaId", loanId == null ? null : UUID.randomUUID().toString());
        payload.put("status", status);
        payload.put("dueAt", dueAt);
        payload.put("returnedAt", returnedAt);
        payload.put("holdId", holdId == null ? null : holdId.toString());
        payload.put("expiresAt", expiresAt);

        GenericRecord record = new GenericData.Record(circulationSchema);
        record.put("eventId", eventId);
        record.put("occurredAt", Instant.now().toString());
        record.put("actor", "member1");
        record.put("correlationId", "corr-" + eventId);
        record.put("traceparent", TRACE);
        record.put("schemaVersion", 1);
        record.put("payload", payload);
        publish(CIRCULATION_TOPIC, eventId, encodeFramed(record, circulationSchemaId()));
    }

    void publishRaw(String topic, byte[] value) throws Exception {
        publish(topic, null, value);
    }

    private void publish(String topic, String key, byte[] value) throws Exception {
        Map<String, Object> properties = new HashMap<>();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        properties.put(ProducerConfig.ACKS_CONFIG, "all");
        try (KafkaProducer<String, byte[]> producer = new KafkaProducer<>(properties)) {
            producer.send(new ProducerRecord<>(topic, key, value)).get(15, TimeUnit.SECONDS);
        }
    }

    private static byte[] encodeFramed(GenericRecord record, int schemaId) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0);
        out.write((schemaId >>> 24) & 0xFF);
        out.write((schemaId >>> 16) & 0xFF);
        out.write((schemaId >>> 8) & 0xFF);
        out.write(schemaId & 0xFF);
        BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(out, null);
        new GenericDatumWriter<GenericRecord>(record.getSchema()).write(record, encoder);
        encoder.flush();
        return out.toByteArray();
    }

    private void awaitSchemaRegistry() throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(schemaRegistryUrl + "/subjects"))
                        .timeout(Duration.ofSeconds(3)).GET().build();
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    return;
                }
            } catch (Exception ignored) {
                // Schema registry process is still starting inside Redpanda.
            }
            Thread.sleep(250);
        }
        throw new IllegalStateException("Schema registry not ready at " + schemaRegistryUrl);
    }
}
