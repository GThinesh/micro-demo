package com.microdemo.reviews.service;

import com.microdemo.reviews.api.ReviewRequest;
import com.microdemo.reviews.domain.Review;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewServiceTest {

    private final ReviewService service = new ReviewService();

    @Test
    void createsAndFetchesReview() {
        Review created = service.create(new ReviewRequest(" book-1 ", 5, " Asha ", "  Great read  "));
        assertNotNull(created.id());
        assertEquals("book-1", created.bookId());
        assertEquals(5, created.rating());
        assertEquals("Asha", created.reviewer());
        assertEquals("Great read", created.comment());
        assertEquals(created, service.get(created.id()));
    }

    @Test
    void defaultsMissingCommentToEmptyString() {
        Review created = service.create(new ReviewRequest("book-1", 4, "Ravi", null));
        assertEquals("", created.comment());
    }

    @Test
    void filtersReviewsByBookId() {
        service.create(new ReviewRequest("book-1", 5, "Asha", "one"));
        service.create(new ReviewRequest("book-2", 3, "Ravi", "two"));
        service.create(new ReviewRequest("book-1", 4, "Meera", "three"));

        List<Review> book1 = service.list("book-1");
        assertEquals(2, book1.size());
        assertTrue(book1.stream().allMatch(review -> review.bookId().equals("book-1")));
        assertEquals(3, service.list(null).size());
        assertEquals(3, service.list("  ").size());
    }

    @Test
    void throwsWhenReviewIsMissing() {
        UUID missing = UUID.fromString("00000000-0000-0000-0000-000000000001");
        ReviewNotFoundException error = assertThrows(ReviewNotFoundException.class, () -> service.get(missing));
        assertTrue(error.getMessage().contains(missing.toString()));
    }
}
