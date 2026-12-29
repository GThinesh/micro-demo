package com.microdemo.circulation.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "loans")
public class Loan {

    @Id
    private UUID id;

    @Column(name = "member_id", nullable = false)
    private UUID memberId;

    @Column(name = "member_username", nullable = false)
    private String memberUsername;

    @Column(name = "book_id", nullable = false)
    private UUID bookId;

    @Column(name = "copy_id", nullable = false)
    private UUID copyId;

    @Column(name = "book_title")
    private String bookTitle;

    @Column(name = "book_author")
    private String bookAuthor;

    @Column(name = "borrowed_at", nullable = false)
    private Instant borrowedAt;

    @Column(name = "due_at", nullable = false)
    private Instant dueAt;

    @Column(name = "returned_at")
    private Instant returnedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private LoanStatus status;

    @Column(name = "saga_id", nullable = false)
    private UUID sagaId;

    protected Loan() {
    }

    private Loan(UUID id, UUID memberId, String memberUsername, UUID bookId, UUID copyId,
                 String bookTitle, String bookAuthor, Instant borrowedAt, Instant dueAt,
                 Instant returnedAt, LoanStatus status, UUID sagaId) {
        this.id = id;
        this.memberId = memberId;
        this.memberUsername = memberUsername;
        this.bookId = bookId;
        this.copyId = copyId;
        this.bookTitle = bookTitle;
        this.bookAuthor = bookAuthor;
        this.borrowedAt = borrowedAt;
        this.dueAt = dueAt;
        this.returnedAt = returnedAt;
        this.status = status;
        this.sagaId = sagaId;
    }

    public static Loan create(UUID memberId, String memberUsername, UUID bookId, UUID copyId,
                              UUID sagaId, String bookTitle, String bookAuthor,
                              Instant borrowedAt, Instant dueAt) {
        return new Loan(
                UUID.randomUUID(),
                memberId,
                memberUsername,
                bookId,
                copyId,
                bookTitle,
                bookAuthor,
                borrowedAt,
                dueAt,
                null,
                LoanStatus.ACTIVE,
                sagaId);
    }

    public void markReturned(Instant returnedAt) {
        if (status == LoanStatus.RETURNED) {
            throw new IllegalStateException("Loan " + id + " is already returned");
        }
        this.status = LoanStatus.RETURNED;
        this.returnedAt = returnedAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getMemberId() {
        return memberId;
    }

    public String getMemberUsername() {
        return memberUsername;
    }

    public UUID getBookId() {
        return bookId;
    }

    public UUID getCopyId() {
        return copyId;
    }

    public String getBookTitle() {
        return bookTitle;
    }

    public String getBookAuthor() {
        return bookAuthor;
    }

    public Instant getBorrowedAt() {
        return borrowedAt;
    }

    public Instant getDueAt() {
        return dueAt;
    }

    public Instant getReturnedAt() {
        return returnedAt;
    }

    public LoanStatus getStatus() {
        return status;
    }

    public UUID getSagaId() {
        return sagaId;
    }
}
