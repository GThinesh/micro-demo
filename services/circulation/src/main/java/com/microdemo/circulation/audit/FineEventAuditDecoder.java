package com.microdemo.circulation.audit;

import com.microdemo.circulation.events.SchemaRegistryClient;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.BinaryDecoder;
import org.apache.avro.io.DecoderFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

/**
 * Decodes schema-registry framed Avro records from fines.events using the
 * shared contract contracts/avro/fine-event.avsc for audit ingestion.
 */
@Component
public class FineEventAuditDecoder {

    private static final String RESOURCE = "avro/fine-event.avsc";
    private static final int WIRE_MAGIC = 0;
    private static final Schema SCHEMA = loadSchema();

    private static Schema loadSchema() {
        try {
            return new Schema.Parser().parse(
                    new ClassPathResource(RESOURCE).getContentAsString(StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new UncheckedIOException("Unable to load Avro schema " + RESOURCE, error);
        }
    }

    public AuditFineEvent decode(byte[] value, SchemaRegistryClient registry) {
        if (value == null || value.length < 5 || value[0] != WIRE_MAGIC) {
            throw new IllegalArgumentException("Not a schema-registry framed Avro event");
        }
        int schemaId = ((value[1] & 0xFF) << 24)
                | ((value[2] & 0xFF) << 16)
                | ((value[3] & 0xFF) << 8)
                | (value[4] & 0xFF);
        Schema writerSchema = registry.fetchSchema(schemaId);
        try {
            BinaryDecoder decoder = DecoderFactory.get().binaryDecoder(value, 5, value.length - 5, null);
            GenericRecord record = new GenericDatumReader<GenericRecord>(writerSchema).read(null, decoder);
            return toEvent(record);
        } catch (IOException error) {
            throw new UncheckedIOException("Unable to decode fine event", error);
        }
    }

    private static AuditFineEvent toEvent(GenericRecord record) {
        GenericRecord payload = (GenericRecord) record.get("payload");
        if (payload == null) {
            throw new IllegalArgumentException("Fine event missing payload");
        }
        String eventId = text(record, "eventId");
        String eventType = text(payload, "eventType");
        if (eventId == null || eventId.isBlank() || eventType == null || eventType.isBlank()) {
            throw new IllegalArgumentException("Fine event missing eventId or eventType");
        }
        return new AuditFineEvent(
                eventId,
                eventType,
                instant(text(record, "occurredAt")),
                text(record, "actor"),
                uuid(text(payload, "fineId")),
                uuid(text(payload, "memberId")),
                uuid(text(payload, "loanId")),
                uuid(text(payload, "bookId")),
                uuid(text(payload, "copyId")),
                number(payload, "amount"),
                number(payload, "outstanding"),
                text(payload, "currency"),
                integer(payload, "days"),
                text(payload, "status"));
    }

    private static String text(GenericRecord record, String field) {
        Object value = record.get(field);
        return value == null ? null : value.toString();
    }

    private static UUID uuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return UUID.fromString(value);
    }

    private static Instant instant(String value) {
        if (value == null || value.isBlank()) {
            return Instant.now();
        }
        return Instant.parse(value);
    }

    private static Long number(GenericRecord record, String field) {
        Object value = record.get(field);
        return value == null ? null : ((Number) value).longValue();
    }

    private static Integer integer(GenericRecord record, String field) {
        Object value = record.get(field);
        return value == null ? null : ((Number) value).intValue();
    }
}
