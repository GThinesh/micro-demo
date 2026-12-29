package com.microdemo.search.events;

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
 * Decodes schema-registry framed Avro values from catalog.events using the
 * shared contract at contracts/avro/catalog-event.avsc.
 */
@Component
public class SearchEventSchema {

    private static final String RESOURCE = "avro/catalog-event.avsc";
    private static final int WIRE_MAGIC = 0;

    private final Schema schema;

    public SearchEventSchema() {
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

    public CatalogEvent decode(byte[] value, IntFunction<Schema> schemaLookup) {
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

    private static CatalogEvent toEvent(GenericRecord record) {
        String eventId = text(record, "eventId");
        if (eventId == null || eventId.isBlank()) {
            throw new IllegalArgumentException("Catalog event missing eventId");
        }
        GenericRecord payload = (GenericRecord) record.get("payload");
        if (payload == null) {
            throw new IllegalArgumentException("Catalog event missing payload");
        }
        String eventType = text(payload, "eventType");
        if (eventType == null || eventType.isBlank()) {
            throw new IllegalArgumentException("Catalog event missing payload.eventType");
        }
        Object schemaVersion = record.get("schemaVersion");
        int version = schemaVersion instanceof Number number ? number.intValue() : 0;
        CatalogEvent.Payload eventPayload = new CatalogEvent.Payload(
                eventType,
                text(payload, "bookId"),
                text(payload, "copyId"),
                text(payload, "title"),
                text(payload, "author"),
                text(payload, "isbn"),
                text(payload, "subject"),
                text(payload, "barcode"),
                bool(payload, "available"));
        return new CatalogEvent(
                eventId,
                text(record, "occurredAt"),
                text(record, "actor"),
                text(record, "correlationId"),
                text(record, "traceparent"),
                version,
                eventPayload);
    }

    private static String text(GenericRecord record, String field) {
        Object value = record.get(field);
        return value == null ? null : value.toString();
    }

    private static Boolean bool(GenericRecord record, String field) {
        Object value = record.get(field);
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        throw new IllegalArgumentException("Field " + field + " is not a boolean");
    }
}
