package com.microdemo.circulation.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

@Schema(description = "Request to borrow one available copy of a book")
public record BorrowRequest(
        @NotNull(message = "bookId is required")
        @Schema(description = "Catalog book id to reserve and lend") UUID bookId) {
}
