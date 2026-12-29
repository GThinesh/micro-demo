package com.microdemo.catalog.storage;

import java.util.Optional;

/** Fallback used when no S3-compatible object storage is configured. */
public class UnavailableMediaStorage implements MediaStorage {

    private static final String MESSAGE = "Object storage is unavailable";

    @Override
    public void put(String key, byte[] data, String contentType) {
        throw new MediaStorageException(MESSAGE);
    }

    @Override
    public Optional<StoredObject> get(String key) {
        throw new MediaStorageException(MESSAGE);
    }

    @Override
    public void delete(String key) {
        throw new MediaStorageException(MESSAGE);
    }
}
