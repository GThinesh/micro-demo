package com.microdemo.catalog.service;

import com.microdemo.catalog.api.ApiException;
import com.microdemo.catalog.api.BookDetailResponse;
import com.microdemo.catalog.cache.CatalogCache;
import com.microdemo.catalog.domain.Book;
import com.microdemo.catalog.repository.BookRepository;
import com.microdemo.catalog.storage.MediaStorage;
import com.microdemo.catalog.storage.StoredObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class BookMediaService {

    private static final Logger log = LoggerFactory.getLogger(BookMediaService.class);

    static final long MAX_COVER_BYTES = 2L * 1024 * 1024;
    static final long MAX_EBOOK_BYTES = 10L * 1024 * 1024;

    private static final Map<String, String> COVER_TYPES = allowedTypes(
            "image/png", "png", "image/jpeg", "jpg", "image/webp", "webp");
    private static final Map<String, String> EBOOK_TYPES = allowedTypes(
            "application/pdf", "pdf", "application/epub+zip", "epub");

    private final BookRepository books;
    private final MediaStorage storage;
    private final CatalogCache cache;

    public BookMediaService(BookRepository books, MediaStorage storage, CatalogCache cache) {
        this.books = books;
        this.storage = storage;
        this.cache = cache;
    }

    @Transactional
    public BookDetailResponse uploadCover(UUID bookId, MultipartFile file) {
        return upload(bookId, file, COVER_TYPES, MAX_COVER_BYTES, "Cover", true);
    }

    @Transactional
    public BookDetailResponse uploadEbook(UUID bookId, MultipartFile file) {
        return upload(bookId, file, EBOOK_TYPES, MAX_EBOOK_BYTES, "E-book", false);
    }

    @Transactional(readOnly = true)
    public StoredMedia cover(UUID bookId) {
        return load(bookId, "cover");
    }

    @Transactional(readOnly = true)
    public StoredMedia ebook(UUID bookId) {
        return load(bookId, "ebook");
    }

    private BookDetailResponse upload(UUID bookId, MultipartFile file, Map<String, String> allowedTypes,
                                      long maxBytes, String label, boolean cover) {
        Book book = findBook(bookId);
        ValidatedFile validated = validate(file, allowedTypes, maxBytes, label);
        String prefix = cover ? "cover" : "ebook";
        String key = "books/" + bookId + "/" + prefix + "-" + UUID.randomUUID() + "." + validated.extension();
        storage.put(key, validated.data(), validated.contentType());
        String previousKey = cover ? book.getCoverObjectKey() : book.getEbookObjectKey();
        if (cover) {
            book.attachCover(key);
        } else {
            book.attachEbook(key);
        }
        books.save(book);
        afterCommit(() -> {
            cache.invalidateBook(bookId);
            deleteBestEffort(previousKey, key);
        });
        return BookDetailResponse.from(book);
    }

    private StoredMedia load(UUID bookId, String kind) {
        Book book = findBook(bookId);
        String key = "cover".equals(kind) ? book.getCoverObjectKey() : book.getEbookObjectKey();
        if (key == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Book " + bookId + " has no " + kind);
        }
        StoredObject object = storage.get(key)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                        "Book " + bookId + " " + kind + " object not found"));
        String contentType = object.contentType() == null
                ? "application/octet-stream"
                : object.contentType();
        return new StoredMedia(object.data(), contentType, kind + "-" + bookId + "." + extensionOf(key));
    }

    private static ValidatedFile validate(MultipartFile file, Map<String, String> allowedTypes,
                                          long maxBytes, String label) {
        if (file == null || file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, label + " file is required");
        }
        String rawType = file.getContentType();
        String contentType = rawType == null
                ? ""
                : rawType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        String extension = allowedTypes.get(contentType);
        if (extension == null) {
            throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    label + " content type must be one of " + String.join(", ", allowedTypes.keySet()));
        }
        if (file.getSize() > maxBytes) {
            throw tooLarge(label, maxBytes);
        }
        byte[] data;
        try {
            data = file.getBytes();
        } catch (IOException error) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Could not read uploaded " + label.toLowerCase(Locale.ROOT));
        }
        if (data.length == 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, label + " file is required");
        }
        if (data.length > maxBytes) {
            throw tooLarge(label, maxBytes);
        }
        return new ValidatedFile(data, contentType, extension);
    }

    private static ApiException tooLarge(String label, long maxBytes) {
        return new ApiException(HttpStatus.valueOf(413),
                label + " file must not exceed " + (maxBytes / (1024 * 1024)) + " MB");
    }

    private static Map<String, String> allowedTypes(String... pairs) {
        Map<String, String> types = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            types.put(pairs[index], pairs[index + 1]);
        }
        return Map.copyOf(types);
    }

    private static String extensionOf(String key) {
        int dot = key.lastIndexOf('.');
        return dot < 0 || dot == key.length() - 1 ? "bin" : key.substring(dot + 1);
    }

    private Book findBook(UUID id) {
        return books.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Book " + id + " not found"));
    }

    private void deleteBestEffort(String key, String currentKey) {
        if (key == null || key.equals(currentKey)) {
            return;
        }
        try {
            storage.delete(key);
        } catch (RuntimeException error) {
            log.warn("Could not delete replaced media object {}: {}", key, error.toString());
        }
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

    private record ValidatedFile(byte[] data, String contentType, String extension) {
    }

    public record StoredMedia(byte[] data, String contentType, String filename) {
    }
}
