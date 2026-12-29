package com.microdemo.notifications.api;

import com.microdemo.notifications.domain.NotificationRecord;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "A member inbox notification created from a domain event")
public record NotificationResponse(
        UUID id,
        UUID memberId,
        @Schema(description = "Domain event that produced this notification, e.g. fine.accrued")
        String eventType,
        String title,
        String body,
        @Schema(description = "Unique id of the source domain event (deduplication key)")
        String sourceEventId,
        @Schema(allowableValues = {"PENDING", "SENT", "FAILED"},
                description = "Email delivery state for the notification")
        String emailStatus,
        @Schema(description = "Number of email delivery attempts made")
        int emailAttempts,
        Instant createdAt,
        @Schema(description = "When the member marked the notification read, null while unread")
        Instant readAt,
        boolean unread) {

    public static NotificationResponse from(NotificationRecord record) {
        return new NotificationResponse(
                record.id(),
                record.memberId(),
                record.eventType(),
                record.title(),
                record.body(),
                record.sourceEventId(),
                record.emailStatus().name(),
                record.emailAttempts(),
                record.createdAt(),
                record.readAt(),
                record.unread());
    }
}
