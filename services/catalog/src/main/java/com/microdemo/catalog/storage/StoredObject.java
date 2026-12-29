package com.microdemo.catalog.storage;

public record StoredObject(byte[] data, String contentType) {
}
