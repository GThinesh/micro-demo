package com.microdemo.fines.events;

/** Decoded subset of circulation.events that the Fines service consumes. */
public record CirculationEvent(
        String eventId,
        String occurredAt,
        String actor,
        String correlationId,
        String traceparent,
        String eventType,
        String loanId,
        String memberId,
        String bookId,
        String copyId,
        String status,
        String dueAt,
        String returnedAt) {
}
