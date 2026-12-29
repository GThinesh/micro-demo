package com.microdemo.members.api;

import com.microdemo.members.domain.MemberStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

@Schema(description = "PII-free member identity for mesh-only service-to-service lookups (no Vault decryption)")
public record InternalMemberIdentity(
        UUID id,
        String username,
        MemberStatus status) {
}
