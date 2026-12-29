package com.microdemo.search.index;

import com.microdemo.search.events.CatalogEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.locks.Lock;

/**
 * Applies catalog events idempotently: the consumer inbox row, search metadata
 * and the Meilisearch document are written for an event only when its eventId
 * has not been processed before. Duplicate deliveries are committed and skipped.
 */
@Component
public class BookIndexer {

    private static final Logger log = LoggerFactory.getLogger(BookIndexer.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate transactionTemplate;
    private final MeilisearchClient meilisearch;
    private final IndexCoordinator coordinator;
    private final Clock clock;

    public BookIndexer(JdbcClient jdbc, TransactionTemplate transactionTemplate,
                       MeilisearchClient meilisearch, IndexCoordinator coordinator, Clock clock) {
        this.jdbc = jdbc;
        this.transactionTemplate = transactionTemplate;
        this.meilisearch = meilisearch;
        this.coordinator = coordinator;
        this.clock = clock;
    }

    public boolean apply(CatalogEvent event) {
        Lock lock = coordinator.lock();
        lock.lock();
        try {
            Boolean processed = transactionTemplate.execute(status -> applyInTransaction(event));
            return Boolean.TRUE.equals(processed);
        } finally {
            lock.unlock();
        }
    }

    private boolean applyInTransaction(CatalogEvent event) {
        CatalogEvent.Payload payload = event.payload();
        int inserted = jdbc.sql("""
                INSERT INTO processed_event (event_id, event_type, processed_at)
                VALUES (:eventId, :eventType, :processedAt)
                ON CONFLICT (event_id) DO NOTHING
                """)
                .param("eventId", event.eventId())
                .param("eventType", payload.eventType())
                .param("processedAt", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .update();
        if (inserted == 0) {
            log.debug("Duplicate catalog event {} ignored", event.eventId());
            return false;
        }

        boolean changed = switch (payload.eventType()) {
            case "book.created", "book.updated" -> applyBook(payload);
            case "copy.created", "copy.updated" -> applyCopy(payload);
            default -> {
                log.warn("Ignoring unsupported catalog event type {}", payload.eventType());
                yield false;
            }
        };
        if (!changed) {
            return true;
        }
        UUID bookId = parseUuid(payload.bookId());
        if (bookId != null) {
            SearchDocument document = buildDocument(bookId);
            if (document != null) {
                meilisearch.upsertDocuments(List.of(document));
            }
        }
        return true;
    }

    private boolean applyBook(CatalogEvent.Payload payload) {
        UUID bookId = parseUuid(payload.bookId());
        if (bookId == null || payload.title() == null || payload.author() == null
                || payload.isbn() == null || payload.subject() == null) {
            log.warn("Skipping catalog event {} with incomplete book fields", payload.eventType());
            return false;
        }
        jdbc.sql("""
                INSERT INTO book_meta (book_id, title, author, isbn, subject, description, updated_at)
                VALUES (:bookId, :title, :author, :isbn, :subject, NULL, :updatedAt)
                ON CONFLICT (book_id) DO UPDATE SET
                    title = EXCLUDED.title,
                    author = EXCLUDED.author,
                    isbn = EXCLUDED.isbn,
                    subject = EXCLUDED.subject,
                    updated_at = EXCLUDED.updated_at
                """)
                .param("bookId", bookId)
                .param("title", payload.title())
                .param("author", payload.author())
                .param("isbn", payload.isbn())
                .param("subject", payload.subject())
                .param("updatedAt", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .update();
        return true;
    }

    private boolean applyCopy(CatalogEvent.Payload payload) {
        UUID bookId = parseUuid(payload.bookId());
        UUID copyId = parseUuid(payload.copyId());
        if (bookId == null || copyId == null) {
            log.warn("Skipping catalog event {} with incomplete copy ids", payload.eventType());
            return false;
        }
        boolean available = payload.available() == null || payload.available();
        jdbc.sql("""
                INSERT INTO book_copy (book_id, copy_id, barcode, available)
                VALUES (:bookId, :copyId, :barcode, :available)
                ON CONFLICT (book_id, copy_id) DO UPDATE SET
                    barcode = COALESCE(EXCLUDED.barcode, book_copy.barcode),
                    available = EXCLUDED.available
                """)
                .param("bookId", bookId)
                .param("copyId", copyId)
                .param("barcode", payload.barcode())
                .param("available", available)
                .update();
        return true;
    }

    private SearchDocument buildDocument(UUID bookId) {
        return jdbc.sql("""
                SELECT m.book_id, m.title, m.author, m.isbn, m.subject, m.description,
                       (SELECT count(*) FROM book_copy c WHERE c.book_id = m.book_id) AS total_copies,
                       (SELECT count(*) FROM book_copy c WHERE c.book_id = m.book_id AND c.available)
                           AS available_copies
                FROM book_meta m
                WHERE m.book_id = :bookId
                """)
                .param("bookId", bookId)
                .query((rs, rowNum) -> new SearchDocument(
                        rs.getObject("book_id", UUID.class),
                        rs.getString("title"),
                        rs.getString("author"),
                        rs.getString("isbn"),
                        rs.getString("subject"),
                        rs.getString("description"),
                        rs.getInt("total_copies"),
                        rs.getInt("available_copies")))
                .optional()
                .orElse(null);
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException error) {
            return null;
        }
    }
}
