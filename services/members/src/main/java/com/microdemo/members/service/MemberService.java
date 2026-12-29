package com.microdemo.members.service;

import com.microdemo.members.api.ApiException;
import com.microdemo.members.api.InternalDelinquencyResponse;
import com.microdemo.members.api.InternalMemberContact;
import com.microdemo.members.api.InternalMemberIdentity;
import com.microdemo.members.api.MemberRegistrationRequest;
import com.microdemo.members.api.MemberResponse;
import com.microdemo.members.api.MemberUpdateRequest;
import com.microdemo.members.crypto.EnvelopeCrypto;
import com.microdemo.members.crypto.EncryptedPii;
import com.microdemo.members.crypto.PiiData;
import com.microdemo.members.domain.Member;
import com.microdemo.members.domain.MemberStatus;
import com.microdemo.members.events.OutboxWriter;
import com.microdemo.members.repository.MemberRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

@Service
public class MemberService {

    private final MemberRepository members;
    private final EnvelopeCrypto crypto;
    private final OutboxWriter outbox;
    private final Clock clock;

    public MemberService(MemberRepository members, EnvelopeCrypto crypto, OutboxWriter outbox, Clock clock) {
        this.members = members;
        this.crypto = crypto;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<MemberResponse> listMembers() {
        return members.findAllByOrderByUsernameAsc().stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public MemberResponse getMember(UUID id) {
        return toResponse(findMember(id));
    }

    @Transactional(readOnly = true)
    public MemberResponse getProfile(String username) {
        Member member = members.findByUsername(username)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                        "No member profile is linked to username " + username));
        return toResponse(member);
    }

    @Transactional
    public MemberResponse register(MemberRegistrationRequest request) {
        String username = request.username().trim();
        if (members.existsByUsername(username)) {
            throw new ApiException(HttpStatus.CONFLICT, "A member with username " + username + " already exists");
        }
        PiiData pii = new PiiData(request.email().trim(), request.phone().trim(), request.address().trim());
        EncryptedPii encrypted = crypto.encrypt(pii);
        Member member = Member.register(username, request.displayName().trim(), encrypted, clock.instant());
        members.save(member);
        outbox.recordMemberEvent("member.registered", member, null);
        return MemberResponse.from(member, pii);
    }

    @Transactional
    public MemberResponse update(UUID id, MemberUpdateRequest request) {
        Member member = findMember(id);
        PiiData pii = new PiiData(request.email().trim(), request.phone().trim(), request.address().trim());
        EncryptedPii encrypted = crypto.encrypt(pii);
        member.updateProfile(request.displayName().trim(), encrypted, clock.instant());
        outbox.recordMemberEvent("member.updated", member, null);
        return MemberResponse.from(member, pii);
    }

    @Transactional
    public MemberResponse suspend(UUID id) {
        return transition(id, MemberStatus.SUSPENDED, "member.suspended");
    }

    @Transactional
    public MemberResponse reactivate(UUID id) {
        return transition(id, MemberStatus.ACTIVE, "member.reactivated");
    }

    @Transactional
    public MemberResponse markDelinquent(UUID id) {
        return transition(id, MemberStatus.DELINQUENT, "member.delinquent");
    }

    /**
     * PII-free identity lookup for mesh-only service-to-service callers such as
     * Fines, which only needs the member id and status and must not depend on
     * Vault Transit decryption.
     */
    @Transactional(readOnly = true)
    public InternalMemberIdentity getIdentityByUsername(String username) {
        Member member = members.findByUsername(username)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                        "No member profile is linked to username " + username));
        return new InternalMemberIdentity(member.getId(), member.getUsername(), member.getStatus());
    }

    /**
     * Mesh-only decrypted contact lookup used by Notifications to deliver
     * email. Returns only the email address alongside the member identity.
     */
    @Transactional(readOnly = true)
    public InternalMemberContact getContactInternal(UUID id) {
        Member member = findMember(id);
        PiiData pii = crypto.decrypt(member.encryptedPii());
        return new InternalMemberContact(member.getId(), member.getUsername(), pii.email());
    }

    /**
     * Idempotent service-to-service delinquency transition used by Fines over
     * the mesh. Does not decrypt PII and does not fail when the member is
     * already DELINQUENT or SUSPENDED (a suspended member stays suspended).
     */
    @Transactional
    public InternalDelinquencyResponse markDelinquentInternal(UUID id) {
        Member member = findMember(id);
        MemberStatus previous = member.getStatus();
        if (previous == MemberStatus.DELINQUENT) {
            return new InternalDelinquencyResponse(member.getId(), member.getUsername(), previous, false);
        }
        if (previous == MemberStatus.ACTIVE) {
            member.changeStatus(MemberStatus.DELINQUENT, clock.instant());
            outbox.recordMemberEvent("member.delinquent", member, previous);
            return new InternalDelinquencyResponse(member.getId(), member.getUsername(),
                    member.getStatus(), true);
        }
        return new InternalDelinquencyResponse(member.getId(), member.getUsername(), previous, false);
    }

    private MemberResponse transition(UUID id, MemberStatus target, String eventType) {
        Member member = findMember(id);
        MemberStatus previous = member.getStatus();
        if (previous == target) {
            throw new ApiException(HttpStatus.CONFLICT, "Member is already " + target);
        }
        if (!previous.canTransitionTo(target)) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Member cannot transition from " + previous + " to " + target);
        }
        member.changeStatus(target, clock.instant());
        outbox.recordMemberEvent(eventType, member, previous);
        return toResponse(member);
    }

    private Member findMember(UUID id) {
        return members.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Member " + id + " not found"));
    }

    private MemberResponse toResponse(Member member) {
        PiiData pii = crypto.decrypt(member.encryptedPii());
        return MemberResponse.from(member, pii);
    }
}
