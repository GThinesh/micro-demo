package com.microdemo.circulation.audit;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

@Schema(description = "Result of recomputing and verifying the audit hash chain")
public record AuditVerification(
        boolean valid,
        long recordsChecked,
        @Schema(description = "1-based position of the first tampered/invalid record; null when valid")
        Long tamperedPosition,
        UUID tamperedRecordId,
        String expectedHash,
        String actualHash,
        String message) {

    public static AuditVerification valid(long recordsChecked) {
        return new AuditVerification(true, recordsChecked, null, null, null, null,
                "Audit chain is valid across " + recordsChecked + " record(s)");
    }

    public static AuditVerification invalid(long recordsChecked, long position, UUID recordId,
                                            String expectedHash, String actualHash, String message) {
        return new AuditVerification(false, recordsChecked, position, recordId,
                expectedHash, actualHash, message);
    }
}
