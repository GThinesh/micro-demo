package com.microdemo.reviews.api;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ReviewRequest(
        @NotBlank @Size(max = 64) String bookId,
        @Min(1) @Max(5) int rating,
        @NotBlank @Size(max = 120) String reviewer,
        @Size(max = 2000) String comment) {
}
