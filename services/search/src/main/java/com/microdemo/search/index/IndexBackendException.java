package com.microdemo.search.index;

public class IndexBackendException extends RuntimeException {

    public IndexBackendException(String message) {
        super(message);
    }

    public IndexBackendException(String message, Throwable cause) {
        super(message, cause);
    }
}
