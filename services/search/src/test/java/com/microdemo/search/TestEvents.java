package com.microdemo.search;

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
 * Publishes schema-registry framed Avro catalog.events records to the
 * Testcontainers Redpanda topic, mirroring Catalog's outbox publisher.
 */
final class TestEvents {

    static final String TOPIC = "catalog.events";
    static final String SUBJECT = "catalog.events-value";

    private final String bootstrapServers;
    private final String schemaRegistryUrl;
    private final Schema schema;
    private final Schema payloadSchema;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();
    private int schemaId = -1;

    TestEvents(String bootstrapServers, String schemaRegistryUrl) {
        this.bootstrapServers = bootstrapServers;
        this.schemaRegistryUrl = schemaRegistryUrl;
        try {
            String raw = new ClassPathResource("avro/catalog-event.avsc")
                    .getContentAsString(StandardCharsets.UTF_8);
            this.schema = new Schema.Parser().parse(raw);
            this.payloadSchema = schema.getField("payload").schema();
        } catch (IOException error) {
            throw new IllegalStateException("Unable to load Avro contract", error);
        }
    }

    synchronized int schemaId() throws Exception {
        if (schemaId > 0) {
            return schemaId;
        }
        awaitSchemaRegistry();
        String raw = new ClassPathResource("avro/catalog-event.avsc")
                .getContentAsString(StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(schemaRegistryUrl + "/subjects/" + SUBJECT + "/versions?normalize=false"))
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
        schemaId = json.readTree(response.body()).path("id").asInt();
        return schemaId;
    }

    void publishBookEvent(String eventId, String eventType, UUID bookId, String title, String author,
                          String isbn, String subject) throws Exception {
        publish(bookEvent(eventId, eventType, bookId, title, author, isbn, subject));
    }

    void publishCopyEvent(String eventId, String eventType, UUID bookId, UUID copyId,
                          String barcode, boolean available) throws Exception {
        publish(copyEvent(eventId, eventType, bookId, copyId, barcode, available));
    }

    byte[] bookEvent(String eventId, String eventType, UUID bookId, String title, String author,
                     String isbn, String subject) throws Exception {
        GenericRecord payload = new GenericData.Record(payloadSchema);
        payload.put("eventType", eventType);
        payload.put("bookId", bookId.toString());
        payload.put("title", title);
        payload.put("author", author);
        payload.put("isbn", isbn);
        payload.put("subject", subject);
        return encode(eventId, payload);
    }

    byte[] copyEvent(String eventId, String eventType, UUID bookId, UUID copyId,
                     String barcode, Boolean available) throws Exception {
        GenericRecord payload = new GenericData.Record(payloadSchema);
        payload.put("eventType", eventType);
        payload.put("bookId", bookId.toString());
        payload.put("copyId", copyId.toString());
        payload.put("barcode", barcode);
        payload.put("available", available);
        return encode(eventId, payload);
    }

    void publish(byte[] value) throws Exception {
        schemaId();
        Map<String, Object> properties = new HashMap<>();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        properties.put(ProducerConfig.ACKS_CONFIG, "all");
        try (KafkaProducer<String, byte[]> producer = new KafkaProducer<>(properties)) {
            producer.send(new ProducerRecord<>(TOPIC, value)).get(15, TimeUnit.SECONDS);
        }
    }

    private byte[] encode(String eventId, GenericRecord payload) throws Exception {
        int id = schemaId();
        GenericRecord record = new GenericData.Record(schema);
        record.put("eventId", eventId);
        record.put("occurredAt", Instant.now().toString());
        record.put("actor", "librarian1");
        record.put("correlationId", UUID.randomUUID().toString());
        record.put("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
        record.put("schemaVersion", 1);
        record.put("payload", payload);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0);
        out.write((id >>> 24) & 0xFF);
        out.write((id >>> 16) & 0xFF);
        out.write((id >>> 8) & 0xFF);
        out.write(id & 0xFF);
        BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(out, null);
        new GenericDatumWriter<GenericRecord>(schema).write(record, encoder);
        encoder.flush();
        return out.toByteArray();
    }

    private void awaitSchemaRegistry() throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(schemaRegistryUrl + "/subjects"))
                        .timeout(Duration.ofSeconds(3)).GET().build();
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    return;
                }
            } catch (Exception ignored) {
                // Schema registry is still starting inside Redpanda.
            }
            Thread.sleep(250);
        }
        throw new IllegalStateException("Schema registry not ready at " + schemaRegistryUrl);
    }
}
