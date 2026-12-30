package com.microdemo.reviews.domain;

import java.time.Instant;
import java.util.UUID;

public record Review(UUID id, String bookId, int rating, String reviewer, String comment, Instant createdAt) {
}
