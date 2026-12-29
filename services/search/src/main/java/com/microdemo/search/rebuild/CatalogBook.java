package com.microdemo.search.rebuild;

import java.util.List;
import java.util.UUID;

public record CatalogBook(
        UUID id,
        String title,
        String author,
        String isbn,
        String subject,
        String description,
        int totalCopies,
        int availableCopies,
        List<CatalogCopy> copies) {

    public record CatalogCopy(UUID id, String barcode, boolean available) {
    }
}
