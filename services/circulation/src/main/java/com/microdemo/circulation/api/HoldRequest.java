package com.microdemo.circulation.api;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record HoldRequest(@NotNull UUID bookId) {
}
