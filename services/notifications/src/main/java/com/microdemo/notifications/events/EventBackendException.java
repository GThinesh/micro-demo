package com.microdemo.notifications.events;

public class EventBackendException extends RuntimeException {

    public EventBackendException(String message) {
        super(message);
    }

    public EventBackendException(String message, Throwable cause) {
        super(message, cause);
    }
}
