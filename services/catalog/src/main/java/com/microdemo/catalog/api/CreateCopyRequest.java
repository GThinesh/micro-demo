package com.microdemo.catalog.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateCopyRequest(@NotBlank @Size(max = 64) String barcode) {
}
