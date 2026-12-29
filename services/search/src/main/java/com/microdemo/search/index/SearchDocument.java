package com.microdemo.search.index;

import java.util.UUID;

public record SearchDocument(
        UUID id,
        String title,
        String author,
        String isbn,
        String subject,
        String description,
        int totalCopies,
        int availableCopies) {
}
