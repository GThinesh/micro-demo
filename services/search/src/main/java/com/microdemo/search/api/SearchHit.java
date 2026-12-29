package com.microdemo.search.api;

import java.util.UUID;

public record SearchHit(
        UUID id,
        String title,
        String author,
        String isbn,
        String subject,
        int totalCopies,
        int availableCopies) {
}
