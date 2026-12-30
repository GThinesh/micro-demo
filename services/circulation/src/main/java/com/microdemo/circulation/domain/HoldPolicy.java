package com.microdemo.circulation.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Hold pickup rules configured per environment. A READY hold expires after a
 * fixed number of calendar days (3 days by default).
 */
public final class HoldPolicy {

    private final int pickupDays;

    public HoldPolicy(int pickupDays) {
        if (pickupDays <= 0) {
            throw new IllegalArgumentException("Hold pickup window must be at least one day");
        }
        this.pickupDays = pickupDays;
    }

    public int pickupDays() {
        return pickupDays;
    }

    public Instant expiresAt(Instant readyAt) {
        if (readyAt == null) {
            throw new IllegalArgumentException("readyAt is required");
        }
        return readyAt.truncatedTo(ChronoUnit.MICROS).plus(pickupDays, ChronoUnit.DAYS);
    }
}
