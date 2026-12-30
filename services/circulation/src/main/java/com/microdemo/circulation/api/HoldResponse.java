package com.microdemo.circulation.api;

import com.microdemo.circulation.domain.Hold;
import com.microdemo.circulation.domain.HoldStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "A member's hold in the FIFO waitlist for a title")
public record HoldResponse(
        UUID id,
        UUID memberId,
        String memberUsername,
        UUID bookId,
        String bookTitle,
        String bookAuthor,
        UUID copyId,
        @Schema(description = "Hold status", allowableValues = {"WAITING", "READY", "FULFILLED", "EXPIRED"})
        HoldStatus status,
        @Schema(description = "1-based FIFO queue position while WAITING; null otherwise")
        Integer position,
        Instant createdAt,
        Instant readyAt,
        Instant expiresAt,
        Instant collectedAt) {

    public static HoldResponse from(Hold hold, Integer position) {
        return new HoldResponse(
                hold.id(),
                hold.memberId(),
                hold.memberUsername(),
                hold.bookId(),
                hold.bookTitle(),
                hold.bookAuthor(),
                hold.copyId(),
                hold.status(),
                hold.status() == HoldStatus.WAITING ? position : null,
                hold.createdAt(),
                hold.readyAt(),
                hold.expiresAt(),
                hold.collectedAt());
    }
}
