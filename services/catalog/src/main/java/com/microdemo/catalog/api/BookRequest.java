package com.microdemo.catalog.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record BookRequest(
        @NotBlank @Size(max = 255) String title,
        @NotBlank @Size(max = 255) String author,
        @NotBlank @Pattern(regexp = "^(?=(?:\\D*\\d){9,13}\\D*$)[0-9Xx -]{10,17}$", message = "must be a valid ISBN (10 or 13 digits, optional hyphens)") String isbn,
        @NotBlank @Size(max = 120) String subject,
        @Size(max = 4000) String description) {
}
