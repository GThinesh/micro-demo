package com.microdemo.catalog.repository;

import com.microdemo.catalog.domain.Book;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BookRepository extends JpaRepository<Book, UUID> {

    @EntityGraph(attributePaths = "copies")
    List<Book> findAllByOrderByTitleAsc();

    @Override
    @EntityGraph(attributePaths = "copies")
    Optional<Book> findById(UUID id);

    /**
     * Locks the book row for the duration of the transaction so concurrent
     * reservations/releases for the same title serialize on its copies.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Book b where b.id = :id")
    Optional<Book> findByIdForUpdate(@Param("id") UUID id);

    boolean existsByIsbn(String isbn);

    boolean existsByIsbnAndIdNot(String isbn, UUID id);
}
