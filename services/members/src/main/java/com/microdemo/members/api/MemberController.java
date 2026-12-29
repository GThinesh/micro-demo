package com.microdemo.members.api;

import com.microdemo.members.service.MemberService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@Tag(name = "Members", description = "Member accounts, lifecycle statuses and Vault Transit envelope-encrypted PII")
@SecurityRequirement(name = "bearerAuth")
public class MemberController {

    private final MemberService memberService;

    public MemberController(MemberService memberService) {
        this.memberService = memberService;
    }

    @GetMapping
    @Operation(summary = "List members", description = "Librarian or admin. Decrypts PII via Vault Transit.")
    public List<MemberResponse> listMembers() {
        return memberService.listMembers();
    }

    @GetMapping("/me")
    @Operation(summary = "Get the signed-in member's own profile",
            description = "Matches the JWT preferred_username claim to a member record. Any member, librarian or admin role.")
    public MemberResponse getOwnProfile(@AuthenticationPrincipal Jwt jwt) {
        String username = jwt.getClaimAsString("preferred_username");
        if (username == null || username.isBlank()) {
            username = jwt.getSubject();
        }
        return memberService.getProfile(username);
    }

    @GetMapping("/{id}")
    @Operation(summary = "View a member by id", description = "Librarian or admin.")
    public MemberResponse getMember(@PathVariable UUID id) {
        return memberService.getMember(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Register a member", description = "Librarian or admin. Status starts ACTIVE.")
    public MemberResponse registerMember(@Valid @RequestBody MemberRegistrationRequest request) {
        return memberService.register(request);
    }

    @PutMapping("/{id}")
    @Operation(summary = "Update a member's details", description = "Librarian or admin. Re-encrypts PII with a fresh data key.")
    public MemberResponse updateMember(@PathVariable UUID id, @Valid @RequestBody MemberUpdateRequest request) {
        return memberService.update(id, request);
    }

    @PostMapping("/{id}/suspend")
    @Operation(summary = "Suspend a member", description = "Librarian or admin. Moves ACTIVE or DELINQUENT to SUSPENDED.")
    public MemberResponse suspendMember(@PathVariable UUID id) {
        return memberService.suspend(id);
    }

    @PostMapping("/{id}/reactivate")
    @Operation(summary = "Reactivate a member", description = "Librarian or admin. Moves SUSPENDED or DELINQUENT to ACTIVE.")
    public MemberResponse reactivateMember(@PathVariable UUID id) {
        return memberService.reactivate(id);
    }

    @PostMapping("/{id}/delinquent")
    @Operation(summary = "Mark a member delinquent", description = "Librarian or admin. Moves ACTIVE to DELINQUENT.")
    public MemberResponse markDelinquent(@PathVariable UUID id) {
        return memberService.markDelinquent(id);
    }
}
