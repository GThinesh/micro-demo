package com.microdemo.circulation.events;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.BinaryDecoder;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.function.IntFunction;

@Component
public class CirculationEventSchema {

    public static final int SCHEMA_VERSION = 1;
    private static final String RESOURCE = "avro/circulation-event.avsc";
    private static final int WIRE_MAGIC = 0;

    private final String rawJson;
    private final Schema schema;
    private final Schema payloadSchema;

    public CirculationEventSchema() {
        try {
            this.rawJson = new ClassPathResource(RESOURCE)
                    .getContentAsString(StandardCharsets.UTF_8);
            this.schema = new Schema.Parser().parse(rawJson);
            this.payloadSchema = schema.getField("payload").schema();
        } catch (IOException error) {
            throw new UncheckedIOException("Unable to load Avro schema " + RESOURCE, error);
        }
    }

    public String schemaJson() {
        return rawJson;
    }

    public Schema schema() {
        return schema;
    }

    public GenericRecord toRecord(OutboxEvent event, ObjectMapper json) {
        GenericRecord payload = new GenericData.Record(payloadSchema);
        JsonNode payloadJson = json.readTree(event.payloadJson());
        for (Schema.Field field : payloadSchema.getFields()) {
            JsonNode value = payloadJson.get(field.name());
            if (value == null || value.isNull()) {
                payload.put(field.name(), null);
            } else {
                payload.put(field.name(), convert(field.schema(), value));
            }
        }

        GenericRecord record = new GenericData.Record(schema);
        record.put("eventId", event.id().toString());
        record.put("occurredAt", event.occurredAt().toString());
        record.put("actor", event.actor());
        record.put("correlationId", event.correlationId());
        record.put("traceparent", event.traceparent());
        record.put("schemaVersion", event.schemaVersion());
        record.put("payload", payload);
        return record;
    }

    public byte[] encode(GenericRecord record, int schemaId) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(WIRE_MAGIC);
            out.write((schemaId >>> 24) & 0xFF);
            out.write((schemaId >>> 16) & 0xFF);
            out.write((schemaId >>> 8) & 0xFF);
            out.write(schemaId & 0xFF);
            BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(out, null);
            new GenericDatumWriter<GenericRecord>(record.getSchema()).write(record, encoder);
            encoder.flush();
            return out.toByteArray();
        } catch (IOException error) {
            throw new UncheckedIOException("Unable to encode Avro event", error);
        }
    }

    public DecodedEvent decode(byte[] value, IntFunction<Schema> schemaLookup) {
        if (value == null || value.length < 5 || value[0] != WIRE_MAGIC) {
            throw new IllegalArgumentException("Not a schema-registry framed Avro event");
        }
        int schemaId = ((value[1] & 0xFF) << 24)
                | ((value[2] & 0xFF) << 16)
                | ((value[3] & 0xFF) << 8)
                | (value[4] & 0xFF);
        Schema writerSchema = schemaLookup.apply(schemaId);
        try {
            BinaryDecoder decoder = DecoderFactory.get().binaryDecoder(value, 5, value.length - 5, null);
            GenericRecord record = new GenericDatumReader<GenericRecord>(writerSchema).read(null, decoder);
            return new DecodedEvent(schemaId, record);
        } catch (IOException error) {
            throw new UncheckedIOException("Unable to decode Avro event", error);
        }
    }

    private static Object convert(Schema schema, JsonNode value) {
        Schema nonNull = schema.getType() == Schema.Type.UNION
                ? schema.getTypes().stream()
                        .filter(type -> type.getType() != Schema.Type.NULL)
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("Union only accepts null"))
                : schema;
        return switch (nonNull.getType()) {
            case STRING, ENUM -> value.asText();
            case INT -> value.asInt();
            case LONG -> value.asLong();
            case BOOLEAN -> value.asBoolean();
            case FLOAT -> (float) value.asDouble();
            case DOUBLE -> value.asDouble();
            default -> throw new IllegalStateException("Unsupported Avro field type " + nonNull.getType());
        };
    }

    public record DecodedEvent(int schemaId, GenericRecord record) {
    }
}
