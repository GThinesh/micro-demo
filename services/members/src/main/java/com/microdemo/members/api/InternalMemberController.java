package com.microdemo.members.api;

import com.microdemo.members.service.MemberService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Mesh-only service-to-service endpoints. These are deliberately not routed
 * by Kong (Kong terminates /api/members/internal with 404), and STRICT ambient
 * mTLS restricts direct in-cluster callers to mesh-enrolled dev workloads.
 */
@RestController
@Tag(name = "Internal", description = "Mesh-only service-to-service endpoints, not exposed by Kong")
public class InternalMemberController {

    private final MemberService memberService;

    public InternalMemberController(MemberService memberService) {
        this.memberService = memberService;
    }

    @GetMapping("/internal/by-username/{username}")
    @Operation(summary = "Look up a member identity by username (internal mesh-only, PII-free)",
            description = "No user JWT: callers must be mesh-enrolled workloads in dev over STRICT mTLS. "
                    + "Returns only id, username and status; never decrypts PII through Vault.")
    public InternalMemberIdentity identityByUsername(@PathVariable String username) {
        return memberService.getIdentityByUsername(username);
    }

    @GetMapping("/internal/{id}/contact")
    @Operation(summary = "Look up a member's decrypted contact email by id (internal mesh-only)",
            description = "No user JWT: callers must be mesh-enrolled workloads in dev over STRICT mTLS. "
                    + "Decrypts the member's PII through Vault Transit and returns only the email needed to "
                    + "deliver notifications; never exposed through Kong.")
    public InternalMemberContact contactById(@PathVariable UUID id) {
        return memberService.getContactInternal(id);
    }

    @PostMapping("/internal/{id}/delinquent")
    @Operation(summary = "Mark a member delinquent (internal mesh-only, idempotent)",
            description = "No user JWT: callers must be mesh-enrolled workloads in dev over STRICT mTLS. "
                    + "ACTIVE -> DELINQUENT records member.delinquent; already DELINQUENT or SUSPENDED "
                    + "returns 200 with changed=false and no event.")
    public InternalDelinquencyResponse markDelinquent(@PathVariable UUID id) {
        return memberService.markDelinquentInternal(id);
    }
}
