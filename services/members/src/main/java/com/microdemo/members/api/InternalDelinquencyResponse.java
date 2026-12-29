package com.microdemo.members.api;

import com.microdemo.members.domain.MemberStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

@Schema(description = "Result of the mesh-only delinquency transition; carries no PII")
public record InternalDelinquencyResponse(
        UUID id,
        String username,
        MemberStatus status,
        boolean changed) {
}
