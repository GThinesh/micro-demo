package com.microdemo.notifications.domain;

import java.time.Instant;
import java.util.UUID;

/** Persisted member inbox entry plus the outcome of its email delivery attempt. */
public record NotificationRecord(
        UUID id,
        UUID memberId,
        String eventType,
        String title,
        String body,
        String sourceEventId,
        EmailStatus emailStatus,
        int emailAttempts,
        String emailError,
        Instant createdAt,
        Instant readAt) {

    public boolean unread() {
        return readAt == null;
    }

    public NotificationRecord markedRead(Instant when) {
        return readAt != null ? this : new NotificationRecord(
                id, memberId, eventType, title, body, sourceEventId,
                emailStatus, emailAttempts, emailError, createdAt, when);
    }
}
