package com.microdemo.circulation.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * A member's place in the FIFO hold queue for a title. The queue order is the
 * monotonically increasing {@code queueSeq}; a READY hold owns a reserved copy
 * until it is fulfilled or its pickup window expires.
 */
public record Hold(
        UUID id,
        UUID memberId,
        String memberUsername,
        UUID bookId,
        String bookTitle,
        String bookAuthor,
        UUID copyId,
        HoldStatus status,
        long queueSeq,
        Instant createdAt,
        Instant readyAt,
        Instant expiresAt,
        Instant collectedAt,
        Instant updatedAt) {

    public boolean isActive() {
        return status == HoldStatus.WAITING || status == HoldStatus.READY;
    }
}
