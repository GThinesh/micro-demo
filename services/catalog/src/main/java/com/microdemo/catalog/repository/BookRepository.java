package com.microdemo.catalog.repository;

import com.microdemo.catalog.domain.Book;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BookRepository extends JpaRepository<Book, UUID> {

    @EntityGraph(attributePaths = "copies")
    List<Book> findAllByOrderByTitleAsc();

    @Override
    @EntityGraph(attributePaths = "copies")
    Optional<Book> findById(UUID id);

    boolean existsByIsbn(String isbn);

    boolean existsByIsbnAndIdNot(String isbn, UUID id);
}
