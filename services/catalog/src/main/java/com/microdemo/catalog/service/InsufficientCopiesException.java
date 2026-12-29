package com.microdemo.catalog.service;

import java.util.UUID;

public class InsufficientCopiesException extends RuntimeException {

    public InsufficientCopiesException(UUID bookId, int requested, int available) {
        super("Insufficient available copies for book " + bookId
                + ": requested " + requested + ", available " + available);
    }
}
