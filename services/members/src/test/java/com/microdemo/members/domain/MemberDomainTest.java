package com.microdemo.members.domain;

import com.microdemo.members.crypto.EncryptedPii;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MemberDomainTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void statusTransitionsFollowLifecycle() {
        assertThat(MemberStatus.ACTIVE.canTransitionTo(MemberStatus.SUSPENDED)).isTrue();
        assertThat(MemberStatus.ACTIVE.canTransitionTo(MemberStatus.DELINQUENT)).isTrue();
        assertThat(MemberStatus.ACTIVE.canTransitionTo(MemberStatus.ACTIVE)).isFalse();
        assertThat(MemberStatus.ACTIVE.canTransitionTo(null)).isFalse();

        assertThat(MemberStatus.SUSPENDED.canTransitionTo(MemberStatus.ACTIVE)).isTrue();
        assertThat(MemberStatus.SUSPENDED.canTransitionTo(MemberStatus.DELINQUENT)).isFalse();
        assertThat(MemberStatus.SUSPENDED.canTransitionTo(MemberStatus.SUSPENDED)).isFalse();

        assertThat(MemberStatus.DELINQUENT.canTransitionTo(MemberStatus.ACTIVE)).isTrue();
        assertThat(MemberStatus.DELINQUENT.canTransitionTo(MemberStatus.SUSPENDED)).isTrue();
        assertThat(MemberStatus.DELINQUENT.canTransitionTo(MemberStatus.DELINQUENT)).isFalse();
    }

    @Test
    void memberLifecycleMutatesOnlyEncryptedPiiAndTimestamps() {
        EncryptedPii first = new EncryptedPii("vault:v1:w1", "e1", "p1", "a1");
        Member member = Member.register("member9", "Member Nine", first, NOW);

        assertThat(member.getId()).isNotNull();
        assertThat(member.getUsername()).isEqualTo("member9");
        assertThat(member.getDisplayName()).isEqualTo("Member Nine");
        assertThat(member.getStatus()).isEqualTo(MemberStatus.ACTIVE);
        assertThat(member.getPiiWrappedKey()).isEqualTo("vault:v1:w1");
        assertThat(member.getEmailCiphertext()).isEqualTo("e1");
        assertThat(member.getPhoneCiphertext()).isEqualTo("p1");
        assertThat(member.getAddressCiphertext()).isEqualTo("a1");
        assertThat(member.encryptedPii()).isEqualTo(first);
        assertThat(member.getCreatedAt()).isEqualTo(NOW);
        assertThat(member.getUpdatedAt()).isEqualTo(NOW);

        Instant later = NOW.plusSeconds(60);
        EncryptedPii second = new EncryptedPii("vault:v1:w2", "e2", "p2", "a2");
        member.updateProfile("Member Nine Updated", second, later);
        assertThat(member.getDisplayName()).isEqualTo("Member Nine Updated");
        assertThat(member.encryptedPii()).isEqualTo(second);
        assertThat(member.getUpdatedAt()).isEqualTo(later);

        member.changeStatus(MemberStatus.SUSPENDED, later.plusSeconds(10));
        assertThat(member.getStatus()).isEqualTo(MemberStatus.SUSPENDED);
        member.changeStatus(MemberStatus.ACTIVE, later.plusSeconds(20));
        assertThat(member.getStatus()).isEqualTo(MemberStatus.ACTIVE);

        assertThatThrownBy(() -> member.changeStatus(MemberStatus.ACTIVE, later))
                .isInstanceOf(IllegalStateException.class);
    }
}
