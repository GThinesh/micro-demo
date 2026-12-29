package com.microdemo.members.domain;

import com.microdemo.members.crypto.EncryptedPii;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "members")
public class Member {

    @Id
    private UUID id;

    @Column(nullable = false, unique = true)
    private String username;

    @Column(name = "display_name", nullable = false)
    private String displayName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private MemberStatus status;

    @Column(name = "pii_wrapped_key", nullable = false, columnDefinition = "text")
    private String piiWrappedKey;

    @Column(name = "email_ciphertext", nullable = false, columnDefinition = "text")
    private String emailCiphertext;

    @Column(name = "phone_ciphertext", nullable = false, columnDefinition = "text")
    private String phoneCiphertext;

    @Column(name = "address_ciphertext", nullable = false, columnDefinition = "text")
    private String addressCiphertext;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Member() {
    }

    private Member(UUID id, String username, String displayName, EncryptedPii encrypted, Instant now) {
        this.id = id;
        this.username = username;
        this.displayName = displayName;
        this.status = MemberStatus.ACTIVE;
        applyPii(encrypted);
        this.createdAt = now;
        this.updatedAt = now;
    }

    public static Member register(String username, String displayName, EncryptedPii encrypted, Instant now) {
        return new Member(UUID.randomUUID(), username, displayName, encrypted, now);
    }

    public void updateProfile(String displayName, EncryptedPii encrypted, Instant now) {
        this.displayName = displayName;
        applyPii(encrypted);
        this.updatedAt = now;
    }

    public void changeStatus(MemberStatus target, Instant now) {
        if (!status.canTransitionTo(target)) {
            throw new IllegalStateException("Member cannot transition from " + status + " to " + target);
        }
        this.status = target;
        this.updatedAt = now;
    }

    private void applyPii(EncryptedPii encrypted) {
        this.piiWrappedKey = encrypted.wrappedKey();
        this.emailCiphertext = encrypted.emailCiphertext();
        this.phoneCiphertext = encrypted.phoneCiphertext();
        this.addressCiphertext = encrypted.addressCiphertext();
    }

    public EncryptedPii encryptedPii() {
        return new EncryptedPii(piiWrappedKey, emailCiphertext, phoneCiphertext, addressCiphertext);
    }

    public UUID getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public String getDisplayName() {
        return displayName;
    }

    public MemberStatus getStatus() {
        return status;
    }

    public String getPiiWrappedKey() {
        return piiWrappedKey;
    }

    public String getEmailCiphertext() {
        return emailCiphertext;
    }

    public String getPhoneCiphertext() {
        return phoneCiphertext;
    }

    public String getAddressCiphertext() {
        return addressCiphertext;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
