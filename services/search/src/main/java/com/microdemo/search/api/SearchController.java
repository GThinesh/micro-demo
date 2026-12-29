package com.microdemo.search.api;

import com.microdemo.search.rebuild.RebuildService;
import com.microdemo.search.search.BookSearchService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/books")
@Tag(name = "Search", description = "Search books read model and index rebuild")
public class SearchController {

    private final BookSearchService searchService;
    private final RebuildService rebuildService;

    public SearchController(BookSearchService searchService, RebuildService rebuildService) {
        this.searchService = searchService;
        this.rebuildService = rebuildService;
    }

    @GetMapping
    public SearchResponse searchBooks(
            @RequestParam(name = "q", defaultValue = "") String query,
            @RequestParam(name = "limit", defaultValue = "20") int limit) {
        return searchService.search(query, limit);
    }

    @PostMapping("/reindex")
    public ResponseEntity<RebuildStatusResponse> reindex() {
        RebuildStatusResponse status = RebuildStatusResponse.from(rebuildService.startRebuild());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(status);
    }

    @GetMapping("/reindex")
    public RebuildStatusResponse rebuildStatus() {
        return RebuildStatusResponse.from(rebuildService.status());
    }
}
