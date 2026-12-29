package com.microdemo.catalog.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class BookTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final BookDetails DETAILS = new BookDetails(
            "Clean Code", "Robert C. Martin", "9780132350884", "Software Engineering", "A handbook");

    @Test
    void newBookHasNoCopies() {
        Book book = Book.create(DETAILS, NOW);

        assertThat(book.getCopies()).isEmpty();
        assertThat(book.totalCopies()).isZero();
        assertThat(book.availableCopies()).isZero();
        assertThat(book.getCreatedAt()).isEqualTo(NOW);
        assertThat(book.getUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void availabilityTracksCopyState() {
        Book book = Book.create(DETAILS, NOW);
        book.addCopy("CC-001");
        Copy second = book.addCopy("CC-002");

        assertThat(book.totalCopies()).isEqualTo(2);
        assertThat(book.availableCopies()).isEqualTo(2);

        second.update("CC-002", false);

        assertThat(book.availableCopies()).isEqualTo(1);
        assertThat(book.getCopies()).hasSize(2);
    }

    @Test
    void updateChangesBookFieldsAndTimestamp() {
        Book book = Book.create(DETAILS, NOW);
        Instant later = NOW.plusSeconds(60);
        BookDetails updated = new BookDetails(
                "New", "New Author", "9780132350885", "New Subject", "New Desc");

        book.update(updated, later);

        assertThat(book.getTitle()).isEqualTo("New");
        assertThat(book.getAuthor()).isEqualTo("New Author");
        assertThat(book.getIsbn()).isEqualTo("9780132350885");
        assertThat(book.getSubject()).isEqualTo("New Subject");
        assertThat(book.getDescription()).isEqualTo("New Desc");
        assertThat(book.getUpdatedAt()).isEqualTo(later);
        assertThat(book.getCreatedAt()).isEqualTo(NOW);
    }
}
