package com.microdemo.circulation.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HoldPolicyTest {

    @Test
    void computesPickupDeadlineDaysAfterReady() {
        HoldPolicy policy = new HoldPolicy(3);
        Instant readyAt = Instant.parse("2026-03-01T10:00:00.123456789Z");

        assertThat(policy.pickupDays()).isEqualTo(3);
        assertThat(policy.expiresAt(readyAt)).isEqualTo(Instant.parse("2026-03-04T10:00:00.123456Z"));
    }

    @Test
    void rejectsInvalidConfigurationAndMissingStart() {
        assertThatThrownBy(() -> new HoldPolicy(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least one day");
        assertThatThrownBy(() -> new HoldPolicy(3).expiresAt(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("readyAt");
    }
}
