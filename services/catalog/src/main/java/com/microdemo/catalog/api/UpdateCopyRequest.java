package com.microdemo.catalog.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record UpdateCopyRequest(
        @NotBlank @Size(max = 64) String barcode,
        @NotNull Boolean available) {
}
