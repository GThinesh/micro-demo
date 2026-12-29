package com.microdemo.catalog.api;

import com.microdemo.catalog.domain.Book;

/** Public API paths for book media objects served through Catalog. */
public final class BookMediaPaths {

    private BookMediaPaths() {
    }

    public static String coverUrl(Book book) {
        return book.getCoverObjectKey() == null ? null : "/api/catalog/books/" + book.getId() + "/cover";
    }

    public static String ebookUrl(Book book) {
        return book.getEbookObjectKey() == null ? null : "/api/catalog/books/" + book.getId() + "/ebook";
    }
}
