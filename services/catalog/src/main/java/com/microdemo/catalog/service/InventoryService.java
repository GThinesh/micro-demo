package com.microdemo.catalog.service;

import com.microdemo.catalog.cache.CatalogCache;
import com.microdemo.catalog.domain.Book;
import com.microdemo.catalog.domain.Copy;
import com.microdemo.catalog.events.OutboxWriter;
import com.microdemo.catalog.repository.BookRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Copy inventory mutations used by the Circulation borrow saga. A pessimistically
 * locked book row serializes concurrent reservations for the same title, and
 * every availability change writes a copy.updated outbox event and invalidates
 * the Redis detail/list cache after commit.
 */
@Service
public class InventoryService {

    private final BookRepository books;
    private final OutboxWriter outbox;
    private final CatalogCache cache;

    public InventoryService(BookRepository books, OutboxWriter outbox, CatalogCache cache) {
        this.books = books;
        this.outbox = outbox;
        this.cache = cache;
    }

    @Transactional
    public List<UUID> reserveCopies(UUID bookId, int count) {
        if (count <= 0) {
            throw new IllegalArgumentException("count must be greater than 0");
        }
        Book book = books.findByIdForUpdate(bookId)
                .orElseThrow(() -> new BookNotFoundException(bookId));
        List<Copy> available = book.getCopies().stream()
                .filter(Copy::isAvailable)
                .toList();
        if (available.size() < count) {
            throw new InsufficientCopiesException(bookId, count, available.size());
        }
        List<UUID> reserved = new ArrayList<>(count);
        for (Copy copy : available.subList(0, count)) {
            copy.setAvailable(false);
            outbox.recordCopyEvent("copy.updated", book, copy);
            reserved.add(copy.getId());
        }
        afterCommit(() -> cache.invalidateBook(bookId));
        return List.copyOf(reserved);
    }

    @Transactional
    public int releaseCopies(UUID bookId, List<UUID> copyIds) {
        Book book = books.findByIdForUpdate(bookId)
                .orElseThrow(() -> new BookNotFoundException(bookId));
        Set<UUID> requested = new HashSet<>(copyIds);
        int released = 0;
        for (Copy copy : book.getCopies()) {
            if (requested.contains(copy.getId()) && !copy.isAvailable()) {
                copy.setAvailable(true);
                outbox.recordCopyEvent("copy.updated", book, copy);
                released++;
            }
        }
        if (released > 0) {
            afterCommit(() -> cache.invalidateBook(bookId));
        }
        return released;
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
