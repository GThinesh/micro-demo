package com.microdemo.catalog.storage;

import java.util.Optional;

/** Stores and retrieves catalog media objects (covers and e-books). */
public interface MediaStorage {

    void put(String key, byte[] data, String contentType);

    Optional<StoredObject> get(String key);

    void delete(String key);
}
