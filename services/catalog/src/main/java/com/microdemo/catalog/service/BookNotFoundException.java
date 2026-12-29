package com.microdemo.catalog.service;

import java.util.UUID;

public class BookNotFoundException extends RuntimeException {

    public BookNotFoundException(UUID bookId) {
        super("Book " + bookId + " not found");
    }
}
