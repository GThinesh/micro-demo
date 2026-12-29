package com.microdemo.catalog.domain;

public record BookDetails(
        String title,
        String author,
        String isbn,
        String subject,
        String description) {
}
