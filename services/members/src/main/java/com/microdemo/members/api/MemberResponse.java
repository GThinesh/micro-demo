package com.microdemo.members.api;

import com.microdemo.members.crypto.PiiData;
import com.microdemo.members.domain.Member;
import com.microdemo.members.domain.MemberStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "A library member with decrypted contact details for authorized callers")
public record MemberResponse(
        UUID id,
        @Schema(description = "Keycloak preferred_username linked to this member record") String username,
        String displayName,
        @Schema(description = "Member lifecycle status", allowableValues = {"ACTIVE", "SUSPENDED", "DELINQUENT"})
        MemberStatus status,
        @Schema(description = "Decrypted from AES-256-GCM ciphertext via a Vault Transit wrapped key") String email,
        String phone,
        String address,
        Instant createdAt,
        Instant updatedAt) {

    public static MemberResponse from(Member member, PiiData pii) {
        return new MemberResponse(
                member.getId(),
                member.getUsername(),
                member.getDisplayName(),
                member.getStatus(),
                pii.email(),
                pii.phone(),
                pii.address(),
                member.getCreatedAt(),
                member.getUpdatedAt());
    }
}
