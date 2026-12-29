package com.microdemo.fines.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Fine rules configured per environment: daily rate, optional grace days after
 * the due date, and the delinquency threshold.
 *
 * <p>Overdue days count every started 24-hour period after the effective due
 * date (dueAt + graceDays), so a loan one second past due has one overdue day.
 * Any instant at or before the effective due date has zero overdue days.</p>
 */
public final class FinePolicy {

    public static final String CURRENCY = "INR";
    private static final long MILLIS_PER_DAY = Duration.ofDays(1).toMillis();

    private final long dailyRate;
    private final int graceDays;
    private final long delinquencyThreshold;

    public FinePolicy(long dailyRate, int graceDays, long delinquencyThreshold) {
        if (dailyRate <= 0) {
            throw new IllegalArgumentException("Daily fine rate must be greater than zero");
        }
        if (graceDays < 0) {
            throw new IllegalArgumentException("Grace days cannot be negative");
        }
        if (delinquencyThreshold < 0) {
            throw new IllegalArgumentException("Delinquency threshold cannot be negative");
        }
        this.dailyRate = dailyRate;
        this.graceDays = graceDays;
        this.delinquencyThreshold = delinquencyThreshold;
    }

    public long dailyRate() {
        return dailyRate;
    }

    public int graceDays() {
        return graceDays;
    }

    public long delinquencyThreshold() {
        return delinquencyThreshold;
    }

    public String currency() {
        return CURRENCY;
    }

    /**
     * Number of overdue days for an item with the given due date observed at
     * {@code asOf}. Partial overdue days count as a full day; grace days extend
     * the due date before counting starts.
     */
    public int overdueDays(Instant dueAt, Instant asOf) {
        if (dueAt == null) {
            throw new IllegalArgumentException("dueAt is required");
        }
        if (asOf == null) {
            throw new IllegalArgumentException("asOf is required");
        }
        Instant effectiveDue = dueAt.plus(graceDays, ChronoUnit.DAYS);
        if (!asOf.isAfter(effectiveDue)) {
            return 0;
        }
        long elapsedMillis = Duration.between(effectiveDue, asOf).toMillis();
        long days = (elapsedMillis + MILLIS_PER_DAY - 1) / MILLIS_PER_DAY;
        return (int) Math.min(days, Integer.MAX_VALUE);
    }

    public long amountForDays(int days) {
        if (days <= 0) {
            return 0;
        }
        return Math.multiplyExact((long) days, dailyRate);
    }

    /** Strictly greater than the threshold marks a member delinquent. */
    public boolean isDelinquent(long totalOutstanding) {
        return totalOutstanding > delinquencyThreshold;
    }
}
