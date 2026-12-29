package com.microdemo.search.api;

import com.microdemo.search.rebuild.RebuildStatus;

import java.time.Instant;

public record RebuildStatusResponse(
        String state,
        String phase,
        int total,
        int processed,
        Instant startedAt,
        Instant completedAt,
        String error) {

    public static RebuildStatusResponse from(RebuildStatus status) {
        return new RebuildStatusResponse(
                status.state(),
                status.phase(),
                status.total(),
                status.processed(),
                status.startedAt(),
                status.completedAt(),
                status.error());
    }
}
