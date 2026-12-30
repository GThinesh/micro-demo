package com.microdemo.notifications.events;

/**
 * Normalized view of the fields Notifications needs from fines.events and
 * circulation.events. Contract-specific decoders map into this record.
 */
public record NotificationEvent(
        String eventId,
        String eventType,
        String occurredAt,
        String fineId,
        String loanId,
        String memberId,
        String bookId,
        String copyId,
        Long amount,
        Long outstanding,
        String currency,
        Integer days,
        String status,
        String dueAt,
        String returnedAt,
        String holdId,
        String expiresAt) {
}
