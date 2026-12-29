package com.microdemo.catalog.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "copies")
public class Copy {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "book_id", nullable = false)
    private Book book;

    @Column(nullable = false, unique = true)
    private String barcode;

    @Column(nullable = false)
    private boolean available;

    protected Copy() {
    }

    Copy(UUID id, Book book, String barcode, boolean available) {
        this.id = id;
        this.book = book;
        this.barcode = barcode;
        this.available = available;
    }

    public void update(String barcode, boolean available) {
        this.barcode = barcode;
        this.available = available;
    }

    public void setAvailable(boolean available) {
        this.available = available;
    }

    public UUID getId() {
        return id;
    }

    public Book getBook() {
        return book;
    }

    public String getBarcode() {
        return barcode;
    }

    public boolean isAvailable() {
        return available;
    }
}
