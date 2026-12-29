package com.microdemo.search.rebuild;

import com.microdemo.search.api.ApiException;
import com.microdemo.search.index.IndexCoordinator;
import com.microdemo.search.index.MeilisearchClient;
import com.microdemo.search.index.SearchDocument;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Rebuilds the Meilisearch index and search metadata from Catalog's public API.
 * Progress lives in the rebuild_status table and is visible through GET
 * /books/reindex while the rebuild runs asynchronously.
 */
@Service
public class RebuildService {

    private static final Logger log = LoggerFactory.getLogger(RebuildService.class);
    private static final int MAX_ERROR_LENGTH = 500;

    private final JdbcClient jdbc;
    private final CatalogClient catalogClient;
    private final MeilisearchClient meilisearch;
    private final IndexCoordinator coordinator;
    private final Clock clock;
    private final ExecutorService executor;
    private final Object startLock = new Object();

    public RebuildService(JdbcClient jdbc, CatalogClient catalogClient, MeilisearchClient meilisearch,
                          IndexCoordinator coordinator, Clock clock) {
        this.jdbc = jdbc;
        this.catalogClient = catalogClient;
        this.meilisearch = meilisearch;
        this.coordinator = coordinator;
        this.clock = clock;
        this.executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "search-rebuild");
            thread.setDaemon(true);
            return thread;
        });
    }

    public RebuildStatus startRebuild() {
        synchronized (startLock) {
            RebuildStatus current = status();
            if ("RUNNING".equals(current.state())) {
                throw new ApiException(HttpStatus.CONFLICT, "A search reindex is already running");
            }
            jdbc.sql("""
                    UPDATE rebuild_status
                    SET state = 'RUNNING', phase = 'fetching', total = 0, processed = 0,
                        started_at = :now, completed_at = NULL, error = NULL
                    WHERE id = 1
                    """)
                    .param("now", now())
                    .update();
            executor.submit(this::runRebuild);
            return status();
        }
    }

    public RebuildStatus status() {
        return jdbc.sql("""
                SELECT state, phase, total, processed, started_at, completed_at, error
                FROM rebuild_status
                WHERE id = 1
                """)
                .query((rs, rowNum) -> {
                    OffsetDateTime startedAt = rs.getObject("started_at", OffsetDateTime.class);
                    OffsetDateTime completedAt = rs.getObject("completed_at", OffsetDateTime.class);
                    return new RebuildStatus(
                            rs.getString("state"),
                            rs.getString("phase"),
                            rs.getInt("total"),
                            rs.getInt("processed"),
                            startedAt == null ? null : startedAt.toInstant(),
                            completedAt == null ? null : completedAt.toInstant(),
                            rs.getString("error"));
                })
                .single();
    }

    private void runRebuild() {
        try {
            List<UUID> bookIds = catalogClient.listBookIds();
            jdbc.sql("UPDATE rebuild_status SET total = :total WHERE id = 1")
                    .param("total", bookIds.size())
                    .update();

            coordinator.lock().lock();
            try {
                update("UPDATE rebuild_status SET phase = 'resetting', processed = 0 WHERE id = 1");
                meilisearch.recreateIndex();
                jdbc.sql("DELETE FROM book_copy").update();
                jdbc.sql("DELETE FROM book_meta").update();
                update("UPDATE rebuild_status SET phase = 'indexing' WHERE id = 1");

                int processed = 0;
                for (UUID bookId : bookIds) {
                    CatalogBook book = catalogClient.fetchBook(bookId);
                    writeMetadata(book);
                    meilisearch.upsertDocuments(List.of(document(book)));
                    processed++;
                    jdbc.sql("UPDATE rebuild_status SET processed = :processed WHERE id = 1")
                            .param("processed", processed)
                            .update();
                }
                jdbc.sql("""
                        UPDATE rebuild_status
                        SET state = 'COMPLETED', phase = 'completed', processed = :total,
                            completed_at = :now
                        WHERE id = 1
                        """)
                        .param("total", processed)
                        .param("now", now())
                        .update();
                log.info("Search reindex completed for {} books", processed);
            } finally {
                coordinator.lock().unlock();
            }
        } catch (RuntimeException error) {
            log.warn("Search reindex failed: {}", error.getMessage());
            markFailed(error);
        }
    }

    private void writeMetadata(CatalogBook book) {
        jdbc.sql("""
                INSERT INTO book_meta (book_id, title, author, isbn, subject, description, updated_at)
                VALUES (:bookId, :title, :author, :isbn, :subject, :description, :updatedAt)
                ON CONFLICT (book_id) DO UPDATE SET
                    title = EXCLUDED.title,
                    author = EXCLUDED.author,
                    isbn = EXCLUDED.isbn,
                    subject = EXCLUDED.subject,
                    description = EXCLUDED.description,
                    updated_at = EXCLUDED.updated_at
                """)
                .param("bookId", book.id())
                .param("title", book.title())
                .param("author", book.author())
                .param("isbn", book.isbn())
                .param("subject", book.subject())
                .param("description", book.description())
                .param("updatedAt", now())
                .update();
        for (CatalogBook.CatalogCopy copy : book.copies()) {
            jdbc.sql("""
                    INSERT INTO book_copy (book_id, copy_id, barcode, available)
                    VALUES (:bookId, :copyId, :barcode, :available)
                    ON CONFLICT (book_id, copy_id) DO UPDATE SET
                        barcode = EXCLUDED.barcode,
                        available = EXCLUDED.available
                    """)
                    .param("bookId", book.id())
                    .param("copyId", copy.id())
                    .param("barcode", copy.barcode())
                    .param("available", copy.available())
                    .update();
        }
    }

    private static SearchDocument document(CatalogBook book) {
        return new SearchDocument(
                book.id(),
                book.title(),
                book.author(),
                book.isbn(),
                book.subject(),
                book.description(),
                book.totalCopies(),
                book.availableCopies());
    }

    private void markFailed(Throwable error) {
        String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        if (message.length() > MAX_ERROR_LENGTH) {
            message = message.substring(0, MAX_ERROR_LENGTH);
        }
        jdbc.sql("""
                UPDATE rebuild_status
                SET state = 'FAILED', phase = 'failed', completed_at = :now, error = :error
                WHERE id = 1
                """)
                .param("now", now())
                .param("error", message)
                .update();
    }

    private void update(String sql) {
        jdbc.sql(sql).update();
    }

    private OffsetDateTime now() {
        Instant instant = clock.instant();
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
