package com.microdemo.catalog.api;

import com.microdemo.catalog.service.BookMediaService;
import com.microdemo.catalog.service.BookMediaService.StoredMedia;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.UUID;

@RestController
@RequestMapping("/books/{id}")
@Tag(name = "Book media", description = "Cover images and e-book files stored in MinIO object storage")
public class BookMediaController {

    private final BookMediaService mediaService;

    public BookMediaController(BookMediaService mediaService) {
        this.mediaService = mediaService;
    }

    @PutMapping(value = "/cover", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload or replace a book cover image (librarian/admin)")
    public BookDetailResponse uploadCover(@PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        return mediaService.uploadCover(id, file);
    }

    @PutMapping(value = "/ebook", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload or replace a book e-book file (librarian/admin)")
    public BookDetailResponse uploadEbook(@PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        return mediaService.uploadEbook(id, file);
    }

    @GetMapping("/cover")
    @Operation(summary = "Download the cover image bytes (public)")
    public ResponseEntity<byte[]> cover(@PathVariable UUID id) {
        return binary(mediaService.cover(id));
    }

    @GetMapping("/ebook")
    @Operation(summary = "Download the e-book file bytes (public)")
    public ResponseEntity<byte[]> ebook(@PathVariable UUID id) {
        return binary(mediaService.ebook(id));
    }

    private static ResponseEntity<byte[]> binary(StoredMedia media) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(media.contentType()))
                .cacheControl(CacheControl.noCache())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline().filename(media.filename()).build().toString())
                .body(media.data());
    }
}
