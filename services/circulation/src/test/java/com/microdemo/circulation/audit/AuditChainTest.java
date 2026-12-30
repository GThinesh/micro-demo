package com.microdemo.circulation.audit;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AuditChainTest {

    private static final Instant OCCURRED_AT = Instant.parse("2026-03-01T10:00:00Z");

    private static AuditRecord record(long seq, String prevHash, String eventType, String payload) {
        UUID id = UUID.randomUUID();
        UUID aggregateId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        Instant occurredAt = OCCURRED_AT.plusSeconds(seq);
        String hash = AuditChain.computeHash(seq, prevHash, eventType, "loan", aggregateId, "member1",
                occurredAt, payload);
        return new AuditRecord(id, seq, eventType, "loan", aggregateId, "member1", occurredAt,
                payload, prevHash, hash, null, occurredAt);
    }

    private static List<AuditRecord> chain(int length) {
        List<AuditRecord> records = new ArrayList<>();
        String prev = AuditChain.GENESIS_HASH;
        for (int index = 1; index <= length; index++) {
            AuditRecord record = record(index, prev, "loan.borrowed", "{\"loanId\":\"" + index + "\"}");
            records.add(record);
            prev = record.hash();
        }
        return records;
    }

    @Test
    void computesDeterministicSha256HashAndValidatesAGenesisChain() {
        List<AuditRecord> records = chain(3);

        assertThat(records.get(0).prevHash()).isEqualTo(AuditChain.GENESIS_HASH);
        assertThat(AuditChain.GENESIS_HASH).hasSize(64);
        assertThat(records.get(0).hash()).hasSize(64);
        assertThat(records.get(1).prevHash()).isEqualTo(records.get(0).hash());
        assertThat(records.get(2).prevHash()).isEqualTo(records.get(1).hash());
        assertThat(records.get(0).hash()).isEqualTo(records.get(0).hash());
        assertThat(records.get(0).hash()).isNotEqualTo(records.get(1).hash());

        AuditVerification verification = AuditChain.verify(records);
        assertThat(verification.valid()).isTrue();
        assertThat(verification.recordsChecked()).isEqualTo(3);
        assertThat(verification.tamperedRecordId()).isNull();
        assertThat(verification.message()).contains("valid");

        AuditVerification empty = AuditChain.verify(List.of());
        assertThat(empty.valid()).isTrue();
        assertThat(empty.recordsChecked()).isZero();
    }

    @Test
    void detectsTamperedPayloadAndReportsRecordAndPosition() {
        List<AuditRecord> records = new ArrayList<>(chain(3));
        AuditRecord original = records.get(1);
        AuditRecord tampered = new AuditRecord(original.id(), original.seq(), original.eventType(),
                original.aggregateType(), original.aggregateId(), original.actor(), original.occurredAt(),
                "{\"loanId\":\"999\"}", original.prevHash(), original.hash(), null, original.createdAt());
        records.set(1, tampered);

        AuditVerification verification = AuditChain.verify(records);
        assertThat(verification.valid()).isFalse();
        assertThat(verification.tamperedPosition()).isEqualTo(2L);
        assertThat(verification.tamperedRecordId()).isEqualTo(original.id());
        assertThat(verification.expectedHash()).isNotEqualTo(verification.actualHash());
        assertThat(verification.recordsChecked()).isEqualTo(1);
        assertThat(verification.message()).contains("Hash mismatch");
    }

    @Test
    void detectsBrokenPreviousHashSequenceGapAndTamperedHash() {
        List<AuditRecord> brokenPrev = new ArrayList<>(chain(2));
        AuditRecord second = brokenPrev.get(1);
        brokenPrev.set(1, new AuditRecord(second.id(), second.seq(), second.eventType(),
                second.aggregateType(), second.aggregateId(), second.actor(), second.occurredAt(),
                second.payload(), "f".repeat(64), second.hash(), null, second.createdAt()));
        AuditVerification prevVerification = AuditChain.verify(brokenPrev);
        assertThat(prevVerification.valid()).isFalse();
        assertThat(prevVerification.tamperedPosition()).isEqualTo(2L);
        assertThat(prevVerification.message()).contains("Previous hash mismatch");

        List<AuditRecord> gap = new ArrayList<>(chain(2));
        AuditRecord first = gap.get(0);
        AuditRecord secondWithGap = gap.get(1);
        gap.set(1, new AuditRecord(secondWithGap.id(), 5, secondWithGap.eventType(),
                secondWithGap.aggregateType(), secondWithGap.aggregateId(), secondWithGap.actor(),
                secondWithGap.occurredAt(), secondWithGap.payload(), secondWithGap.prevHash(),
                secondWithGap.hash(), null, secondWithGap.createdAt()));
        AuditVerification gapVerification = AuditChain.verify(gap);
        assertThat(gapVerification.valid()).isFalse();
        assertThat(gapVerification.tamperedPosition()).isEqualTo(2L);
        assertThat(gapVerification.message()).contains("Sequence gap");

        List<AuditRecord> tamperedHash = new ArrayList<>(chain(1));
        AuditRecord only = tamperedHash.get(0);
        tamperedHash.set(0, new AuditRecord(only.id(), only.seq(), only.eventType(),
                only.aggregateType(), only.aggregateId(), only.actor(), only.occurredAt(),
                only.payload(), only.prevHash(), "a".repeat(64), null, only.createdAt()));
        AuditVerification hashVerification = AuditChain.verify(tamperedHash);
        assertThat(hashVerification.valid()).isFalse();
        assertThat(hashVerification.tamperedPosition()).isEqualTo(1L);
        assertThat(hashVerification.actualHash()).isEqualTo("a".repeat(64));
        assertThat(first.id()).isNotEqualTo(only.id());
    }

    @Test
    void buildsStableAnchorObjectKeys() {
        LocalDate date = LocalDate.of(2026, 4, 1);

        assertThat(AuditChain.anchorKey("audit-anchors/", date)).isEqualTo("audit-anchors/2026-04-01.json");
        assertThat(AuditChain.anchorKey("audit-anchors", date)).isEqualTo("audit-anchors/2026-04-01.json");
        assertThat(AuditChain.anchorKey("", date)).isEqualTo("2026-04-01.json");
        assertThat(AuditChain.anchorKey(null, date)).isEqualTo("2026-04-01.json");
    }
}
