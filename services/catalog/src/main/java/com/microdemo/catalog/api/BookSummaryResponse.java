package com.microdemo.catalog.api;

import com.microdemo.catalog.domain.Book;

import java.util.UUID;

public record BookSummaryResponse(
        UUID id,
        String title,
        String author,
        String isbn,
        String subject,
        int totalCopies,
        int availableCopies) {

    public static BookSummaryResponse from(Book book) {
        return new BookSummaryResponse(
                book.getId(),
                book.getTitle(),
                book.getAuthor(),
                book.getIsbn(),
                book.getSubject(),
                book.totalCopies(),
                (int) book.availableCopies());
    }
}
