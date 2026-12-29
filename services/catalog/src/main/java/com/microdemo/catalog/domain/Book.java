package com.microdemo.catalog.domain;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "books")
public class Book {

    @Id
    private UUID id;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private String author;

    @Column(nullable = false, unique = true)
    private String isbn;

    @Column(nullable = false)
    private String subject;

    @Column(columnDefinition = "text")
    private String description;

    @Column(name = "cover_object_key", length = 255)
    private String coverObjectKey;

    @Column(name = "ebook_object_key", length = 255)
    private String ebookObjectKey;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @OneToMany(mappedBy = "book", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<Copy> copies = new ArrayList<>();

    protected Book() {
    }

    private Book(UUID id, BookDetails details, Instant now) {
        this.id = id;
        apply(details);
        this.createdAt = now;
        this.updatedAt = now;
    }

    public static Book create(BookDetails details, Instant now) {
        return new Book(UUID.randomUUID(), details, now);
    }

    public void update(BookDetails details, Instant now) {
        apply(details);
        this.updatedAt = now;
    }

    private void apply(BookDetails details) {
        this.title = details.title();
        this.author = details.author();
        this.isbn = details.isbn();
        this.subject = details.subject();
        this.description = details.description();
    }

    public void attachCover(String objectKey) {
        this.coverObjectKey = objectKey;
    }

    public void attachEbook(String objectKey) {
        this.ebookObjectKey = objectKey;
    }

    public Copy addCopy(String barcode) {
        Copy copy = new Copy(UUID.randomUUID(), this, barcode, true);
        copies.add(copy);
        return copy;
    }

    public long availableCopies() {
        return copies.stream().filter(Copy::isAvailable).count();
    }

    public int totalCopies() {
        return copies.size();
    }

    public UUID getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getAuthor() {
        return author;
    }

    public String getIsbn() {
        return isbn;
    }

    public String getSubject() {
        return subject;
    }

    public String getDescription() {
        return description;
    }

    public String getCoverObjectKey() {
        return coverObjectKey;
    }

    public String getEbookObjectKey() {
        return ebookObjectKey;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public List<Copy> getCopies() {
        return Collections.unmodifiableList(copies);
    }
}
