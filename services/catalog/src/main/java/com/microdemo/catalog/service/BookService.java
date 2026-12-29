package com.microdemo.catalog.service;

import com.microdemo.catalog.api.ApiException;
import com.microdemo.catalog.api.BookDetailResponse;
import com.microdemo.catalog.api.BookRequest;
import com.microdemo.catalog.api.BookSummaryResponse;
import com.microdemo.catalog.api.CopyResponse;
import com.microdemo.catalog.api.CreateCopyRequest;
import com.microdemo.catalog.api.UpdateCopyRequest;
import com.microdemo.catalog.cache.CatalogCache;
import com.microdemo.catalog.domain.Book;
import com.microdemo.catalog.domain.BookDetails;
import com.microdemo.catalog.domain.Copy;
import com.microdemo.catalog.domain.Isbn;
import com.microdemo.catalog.events.OutboxWriter;
import com.microdemo.catalog.repository.BookRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class BookService {

    private final BookRepository books;
    private final OutboxWriter outbox;
    private final CatalogCache cache;
    private final Clock clock;
    private final int defaultCopies;

    public BookService(BookRepository books, OutboxWriter outbox, CatalogCache cache, Clock clock,
                       @Value("${catalog.default-copies:3}") int defaultCopies) {
        this.books = books;
        this.outbox = outbox;
        this.cache = cache;
        this.clock = clock;
        this.defaultCopies = defaultCopies;
    }

    @Transactional(readOnly = true)
    public List<BookSummaryResponse> listBooks() {
        Optional<List<BookSummaryResponse>> cached = cache.listBooks();
        if (cached.isPresent()) {
            return cached.get();
        }
        List<BookSummaryResponse> summaries = books.findAllByOrderByTitleAsc().stream()
                .map(BookSummaryResponse::from)
                .toList();
        cache.putListBooks(summaries);
        return summaries;
    }

    @Transactional(readOnly = true)
    public BookDetailResponse getBook(UUID id) {
        Optional<BookDetailResponse> cached = cache.bookDetail(id);
        if (cached.isPresent()) {
            return cached.get();
        }
        BookDetailResponse book = BookDetailResponse.from(findBook(id));
        cache.putBookDetail(id, book);
        return book;
    }

    @Transactional(readOnly = true)
    public List<CopyResponse> listCopies(UUID bookId) {
        return findBook(bookId).getCopies().stream()
                .map(CopyResponse::from)
                .toList();
    }

    @Transactional
    public BookDetailResponse createBook(BookRequest request) {
        BookDetails details = details(request);
        ensureIsbnAvailable(details.isbn(), null);
        Book book = Book.create(details, clock.instant());
        for (int number = 1; number <= defaultCopies; number++) {
            book.addCopy(details.isbn() + "-" + String.format("%02d", number));
        }
        Book saved = books.save(book);
        outbox.recordBookEvent("book.created", saved);
        afterCommit(cache::invalidateList);
        return BookDetailResponse.from(saved);
    }

    @Transactional
    public BookDetailResponse updateBook(UUID id, BookRequest request) {
        Book book = findBook(id);
        BookDetails details = details(request);
        ensureIsbnAvailable(details.isbn(), id);
        book.update(details, clock.instant());
        outbox.recordBookEvent("book.updated", book);
        afterCommit(() -> cache.invalidateBook(id));
        return BookDetailResponse.from(book);
    }

    @Transactional
    public CopyResponse addCopy(UUID bookId, CreateCopyRequest request) {
        Book book = findBook(bookId);
        Copy copy = book.addCopy(request.barcode().trim());
        books.save(book);
        outbox.recordCopyEvent("copy.created", book, copy);
        afterCommit(() -> cache.invalidateBook(bookId));
        return CopyResponse.from(copy);
    }

    @Transactional
    public CopyResponse updateCopy(UUID bookId, UUID copyId, UpdateCopyRequest request) {
        Book book = findBook(bookId);
        Copy copy = book.getCopies().stream()
                .filter(candidate -> candidate.getId().equals(copyId))
                .findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                        "Copy " + copyId + " not found on book " + bookId));
        copy.update(request.barcode().trim(), request.available());
        outbox.recordCopyEvent("copy.updated", book, copy);
        afterCommit(() -> cache.invalidateBook(bookId));
        return CopyResponse.from(copy);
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

    private BookDetails details(BookRequest request) {
        return new BookDetails(
                request.title().trim(),
                request.author().trim(),
                isbn(request.isbn()),
                request.subject().trim(),
                trimToNull(request.description()));
    }

    private static String isbn(String raw) {
        try {
            return Isbn.of(raw).value();
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ISBN must be a valid ISBN-10 or ISBN-13");
        }
    }

    private void ensureIsbnAvailable(String isbn, UUID excludedBookId) {
        boolean taken = excludedBookId == null
                ? books.existsByIsbn(isbn)
                : books.existsByIsbnAndIdNot(isbn, excludedBookId);
        if (taken) {
            throw new ApiException(HttpStatus.CONFLICT, "A book with ISBN " + isbn + " already exists");
        }
    }

    private Book findBook(UUID id) {
        return books.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Book " + id + " not found"));
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
