package com.microdemo.catalog.api;

import com.microdemo.catalog.domain.Book;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record BookDetailResponse(
        UUID id,
        String title,
        String author,
        String isbn,
        String subject,
        String description,
        String coverUrl,
        String ebookUrl,
        int totalCopies,
        int availableCopies,
        List<CopyResponse> copies,
        Instant createdAt,
        Instant updatedAt) {

    public static BookDetailResponse from(Book book) {
        List<CopyResponse> copies = book.getCopies().stream()
                .map(CopyResponse::from)
                .toList();
        return new BookDetailResponse(
                book.getId(),
                book.getTitle(),
                book.getAuthor(),
                book.getIsbn(),
                book.getSubject(),
                book.getDescription(),
                BookMediaPaths.coverUrl(book),
                BookMediaPaths.ebookUrl(book),
                book.totalCopies(),
                (int) book.availableCopies(),
                copies,
                book.getCreatedAt(),
                book.getUpdatedAt());
    }
}
