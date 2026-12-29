package com.microdemo.catalog.api;

import com.microdemo.catalog.service.BookService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/books")
@Tag(name = "Books", description = "Catalog books and their physical copies")
public class BookController {

    private final BookService bookService;

    public BookController(BookService bookService) {
        this.bookService = bookService;
    }

    @GetMapping
    public List<BookSummaryResponse> listBooks() {
        return bookService.listBooks();
    }

    @GetMapping("/{id}")
    public BookDetailResponse getBook(@PathVariable UUID id) {
        return bookService.getBook(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BookDetailResponse createBook(@Valid @RequestBody BookRequest request) {
        return bookService.createBook(request);
    }

    @PutMapping("/{id}")
    public BookDetailResponse updateBook(@PathVariable UUID id, @Valid @RequestBody BookRequest request) {
        return bookService.updateBook(id, request);
    }

    @GetMapping("/{id}/copies")
    public List<CopyResponse> listCopies(@PathVariable UUID id) {
        return bookService.listCopies(id);
    }

    @PostMapping("/{id}/copies")
    @ResponseStatus(HttpStatus.CREATED)
    public CopyResponse addCopy(@PathVariable UUID id, @Valid @RequestBody CreateCopyRequest request) {
        return bookService.addCopy(id, request);
    }

    @PutMapping("/{id}/copies/{copyId}")
    public CopyResponse updateCopy(@PathVariable UUID id, @PathVariable UUID copyId,
                                   @Valid @RequestBody UpdateCopyRequest request) {
        return bookService.updateCopy(id, copyId, request);
    }
}
