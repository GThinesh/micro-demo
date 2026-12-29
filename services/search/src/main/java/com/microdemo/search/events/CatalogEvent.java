package com.microdemo.search.events;

public record CatalogEvent(
        String eventId,
        String occurredAt,
        String actor,
        String correlationId,
        String traceparent,
        int schemaVersion,
        Payload payload) {

    public record Payload(
            String eventType,
            String bookId,
            String copyId,
            String title,
            String author,
            String isbn,
            String subject,
            String barcode,
            Boolean available) {
    }
}
