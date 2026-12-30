package com.microdemo.circulation.audit;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Pure SHA-256 hash-chain and anchor-key rules for the audit log. Each record
 * hashes its contiguous sequence number, previous hash, canonical content and
 * payload; the first record chains from {@link #GENESIS_HASH}.
 */
public final class AuditChain {

    public static final String GENESIS_HASH = "0".repeat(64);

    private AuditChain() {
    }

    public static String computeHash(long seq, String prevHash, String eventType, String aggregateType,
                                     UUID aggregateId, String actor, Instant occurredAt, String payload) {
        String canonical = seq + "\n"
                + prevHash + "\n"
                + eventType + "\n"
                + aggregateType + "\n"
                + aggregateId + "\n"
                + actor + "\n"
                + occurredAt + "\n"
                + payload;
        return sha256Hex(canonical);
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is not available", error);
        }
    }

    public static AuditVerification verify(List<AuditRecord> records) {
        String expectedPrev = GENESIS_HASH;
        long expectedSeq = 1;
        for (AuditRecord record : records) {
            if (record.seq() != expectedSeq) {
                return AuditVerification.invalid(expectedSeq - 1, expectedSeq, record.id(),
                        expectedPrev, record.prevHash(),
                        "Sequence gap: expected record " + expectedSeq + " but found " + record.seq());
            }
            if (!expectedPrev.equals(record.prevHash())) {
                return AuditVerification.invalid(expectedSeq - 1, expectedSeq, record.id(),
                        expectedPrev, record.prevHash(),
                        "Previous hash mismatch at record " + expectedSeq);
            }
            String expectedHash = computeHash(record.seq(), record.prevHash(), record.eventType(),
                    record.aggregateType(), record.aggregateId(), record.actor(), record.occurredAt(),
                    record.payload());
            if (!expectedHash.equals(record.hash())) {
                return AuditVerification.invalid(expectedSeq - 1, expectedSeq, record.id(),
                        expectedHash, record.hash(),
                        "Hash mismatch at record " + expectedSeq + ": content was modified");
            }
            expectedPrev = record.hash();
            expectedSeq++;
        }
        return AuditVerification.valid(records.size());
    }

    public static String anchorKey(String prefix, LocalDate date) {
        String normalized = prefix == null ? "" : prefix;
        if (!normalized.isEmpty() && !normalized.endsWith("/")) {
            normalized = normalized + "/";
        }
        return normalized + date + ".json";
    }
}
