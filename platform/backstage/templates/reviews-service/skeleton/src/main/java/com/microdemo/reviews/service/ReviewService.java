package com.microdemo.reviews.service;

import com.microdemo.reviews.api.ReviewRequest;
import com.microdemo.reviews.domain.Review;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class ReviewService {

    // Walking-skeleton storage; replace with a persistent repository and Flyway
    // migrations when the service grows its own database.
    private final Map<UUID, Review> reviews = new ConcurrentHashMap<>();

    public Review create(ReviewRequest request) {
        Review review = new Review(
                UUID.randomUUID(),
                request.bookId().trim(),
                request.rating(),
                request.reviewer().trim(),
                request.comment() == null ? "" : request.comment().trim(),
                Instant.now());
        reviews.put(review.id(), review);
        return review;
    }

    public Review get(UUID id) {
        Review review = reviews.get(id);
        if (review == null) {
            throw new ReviewNotFoundException(id);
        }
        return review;
    }

    public List<Review> list(String bookId) {
        return reviews.values().stream()
                .filter(review -> bookId == null || bookId.isBlank() || review.bookId().equals(bookId))
                .sorted(Comparator.comparing(Review::createdAt).reversed()
                        .thenComparing(review -> review.id().toString()))
                .toList();
    }
}
