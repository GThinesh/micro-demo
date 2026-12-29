package com.microdemo.members.crypto;

public record EncryptedPii(
        String wrappedKey,
        String emailCiphertext,
        String phoneCiphertext,
        String addressCiphertext) {
}
