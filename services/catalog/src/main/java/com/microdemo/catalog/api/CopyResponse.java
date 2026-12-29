package com.microdemo.catalog.api;

import com.microdemo.catalog.domain.Copy;

import java.util.UUID;

public record CopyResponse(UUID id, String barcode, boolean available) {

    public static CopyResponse from(Copy copy) {
        return new CopyResponse(copy.getId(), copy.getBarcode(), copy.isAvailable());
    }
}
