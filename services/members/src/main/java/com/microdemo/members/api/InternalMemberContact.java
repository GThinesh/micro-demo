package com.microdemo.members.api;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

@Schema(description = "Mesh-only decrypted contact details for service-to-service notification delivery")
public record InternalMemberContact(
        UUID id,
        String username,
        String email) {
}
