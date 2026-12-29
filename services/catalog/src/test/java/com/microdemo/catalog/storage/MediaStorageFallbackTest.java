package com.microdemo.catalog.storage;

import com.microdemo.catalog.api.ApiExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MediaStorageFallbackTest {

    @Test
    void missingS3ConfigurationUsesUnavailableStorageAndMapsToProblemDetail503() {
        MediaStorage storage = new MediaStorageConfig()
                .mediaStorage("", "access", "secret", "catalog-media", "us-east-1");

        assertThat(storage).isInstanceOf(UnavailableMediaStorage.class);
        assertThatThrownBy(() -> storage.put("key", new byte[]{1}, "image/png"))
                .isInstanceOf(MediaStorageException.class);
        assertThatThrownBy(() -> storage.get("key"))
                .isInstanceOf(MediaStorageException.class);
        assertThatThrownBy(() -> storage.delete("key"))
                .isInstanceOf(MediaStorageException.class);

        ResponseEntity<ProblemDetail> response = new ApiExceptionHandler()
                .handleStorage(new MediaStorageException("down"));
        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getDetail()).isEqualTo("Object storage is unavailable");
    }
}
