package com.microdemo.search.rebuild;

import java.time.Instant;

public record RebuildStatus(
        String state,
        String phase,
        int total,
        int processed,
        Instant startedAt,
        Instant completedAt,
        String error) {
}
