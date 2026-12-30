package com.microdemo.notifications.events;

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
import java.util.function.IntFunction;

/**
 * Decodes schema-registry framed Avro values from fines.events using the
 * shared contract at contracts/avro/fine-event.avsc.
 */
@Component
public class FineEventSchema {

    private static final String RESOURCE = "avro/fine-event.avsc";
    private static final int WIRE_MAGIC = 0;

    private final Schema schema;

    public FineEventSchema() {
        try {
            String rawJson = new ClassPathResource(RESOURCE).getContentAsString(StandardCharsets.UTF_8);
            this.schema = new Schema.Parser().parse(rawJson);
        } catch (IOException error) {
            throw new UncheckedIOException("Unable to load Avro schema " + RESOURCE, error);
        }
    }

    public Schema schema() {
        return schema;
    }

    public NotificationEvent decode(byte[] value, IntFunction<Schema> schemaLookup) {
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
            return toEvent(record);
        } catch (IOException error) {
            throw new UncheckedIOException("Unable to decode Avro event", error);
        }
    }

    private static NotificationEvent toEvent(GenericRecord record) {
        String eventId = text(record, "eventId");
        if (eventId == null || eventId.isBlank()) {
            throw new IllegalArgumentException("Fine event missing eventId");
        }
        GenericRecord payload = (GenericRecord) record.get("payload");
        if (payload == null) {
            throw new IllegalArgumentException("Fine event missing payload");
        }
        String eventType = text(payload, "eventType");
        if (eventType == null || eventType.isBlank()) {
            throw new IllegalArgumentException("Fine event missing payload.eventType");
        }
        return new NotificationEvent(
                eventId,
                eventType,
                text(record, "occurredAt"),
                text(payload, "fineId"),
                text(payload, "loanId"),
                text(payload, "memberId"),
                text(payload, "bookId"),
                text(payload, "copyId"),
                number(payload, "amount"),
                number(payload, "outstanding"),
                text(payload, "currency"),
                integer(payload, "days"),
                text(payload, "status"),
                null,
                null,
                null,
                null);
    }

    private static String text(GenericRecord record, String field) {
        Object value = record.get(field);
        return value == null ? null : value.toString();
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
