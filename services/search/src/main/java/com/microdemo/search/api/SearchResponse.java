package com.microdemo.search.api;

import java.util.List;

public record SearchResponse(
        String query,
        List<SearchHit> hits,
        long estimatedTotalHits,
        int limit) {
}
