package com.microdemo.members.crypto;

public interface VaultTransitClient {

    String encrypt(String plaintextBase64);

    String decrypt(String ciphertext);
}
