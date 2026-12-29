package com.microdemo.search.search;

import com.microdemo.search.api.ApiException;
import com.microdemo.search.api.SearchHit;
import com.microdemo.search.api.SearchResponse;
import com.microdemo.search.index.MeilisearchClient;
import com.microdemo.search.index.SearchDocument;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class BookSearchService {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;

    private final MeilisearchClient meilisearch;

    public BookSearchService(MeilisearchClient meilisearch) {
        this.meilisearch = meilisearch;
    }

    public SearchResponse search(String rawQuery, int limit) {
        int effectiveLimit = Math.clamp(limit, 1, MAX_LIMIT);
        if (limit < 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "limit must be between 1 and " + MAX_LIMIT);
        }
        String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) {
            return new SearchResponse("", List.of(), 0, effectiveLimit);
        }
        MeilisearchClient.SearchResult result = meilisearch.search(query, effectiveLimit);
        List<SearchHit> hits = result.documents().stream()
                .map(BookSearchService::toHit)
                .toList();
        return new SearchResponse(query, hits, result.estimatedTotalHits(), effectiveLimit);
    }

    private static SearchHit toHit(SearchDocument document) {
        return new SearchHit(
                document.id(),
                document.title(),
                document.author(),
                document.isbn(),
                document.subject(),
                document.totalCopies(),
                document.availableCopies());
    }
}
