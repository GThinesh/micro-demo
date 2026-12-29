package com.microdemo.members.crypto;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * Envelope encryption for member PII: a fresh 256-bit data key per record
 * encrypts each PII field with AES-256-GCM, and Vault Transit wraps the data
 * key. Plaintext PII never leaves this component for the database.
 */
@Component
public class EnvelopeCrypto {

    private static final int DATA_KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private final VaultTransitClient vault;
    private final SecureRandom random;

    @Autowired
    public EnvelopeCrypto(VaultTransitClient vault) {
        this(vault, new SecureRandom());
    }

    EnvelopeCrypto(VaultTransitClient vault, SecureRandom random) {
        this.vault = vault;
        this.random = random;
    }

    public EncryptedPii encrypt(PiiData pii) {
        if (pii == null || pii.email() == null || pii.phone() == null || pii.address() == null) {
            throw new PiiCryptoException("All PII fields are required for encryption");
        }
        byte[] dataKey = new byte[DATA_KEY_BYTES];
        random.nextBytes(dataKey);
        try {
            String wrappedKey = vault.encrypt(Base64.getEncoder().encodeToString(dataKey));
            SecretKeySpec keySpec = new SecretKeySpec(dataKey, "AES");
            return new EncryptedPii(
                    wrappedKey,
                    encryptField(keySpec, pii.email()),
                    encryptField(keySpec, pii.phone()),
                    encryptField(keySpec, pii.address()));
        } finally {
            Arrays.fill(dataKey, (byte) 0);
        }
    }

    public PiiData decrypt(EncryptedPii encrypted) {
        if (encrypted == null || encrypted.wrappedKey() == null
                || encrypted.emailCiphertext() == null
                || encrypted.phoneCiphertext() == null
                || encrypted.addressCiphertext() == null) {
            throw new PiiCryptoException("Incomplete encrypted PII record");
        }
        byte[] dataKey;
        try {
            dataKey = Base64.getDecoder().decode(vault.decrypt(encrypted.wrappedKey()));
        } catch (IllegalArgumentException error) {
            throw new PiiCryptoException("Wrapped data key is not valid base64", error);
        }
        if (dataKey.length != DATA_KEY_BYTES) {
            Arrays.fill(dataKey, (byte) 0);
            throw new PiiCryptoException("Unwrapped data key has an invalid length");
        }
        try {
            SecretKeySpec keySpec = new SecretKeySpec(dataKey, "AES");
            return new PiiData(
                    decryptField(keySpec, encrypted.emailCiphertext()),
                    decryptField(keySpec, encrypted.phoneCiphertext()),
                    decryptField(keySpec, encrypted.addressCiphertext()));
        } finally {
            Arrays.fill(dataKey, (byte) 0);
        }
    }

    private String encryptField(SecretKeySpec key, String plaintext) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ciphertext, 0, combined, iv.length, ciphertext.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (GeneralSecurityException error) {
            throw new PiiCryptoException("Unable to encrypt PII field", error);
        }
    }

    private String decryptField(SecretKeySpec key, String encoded) {
        byte[] combined;
        try {
            combined = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException error) {
            throw new PiiCryptoException("Encrypted PII field is not valid base64", error);
        }
        if (combined.length <= IV_BYTES) {
            throw new PiiCryptoException("Encrypted PII field is too short");
        }
        try {
            byte[] iv = Arrays.copyOfRange(combined, 0, IV_BYTES);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] plaintext = cipher.doFinal(combined, IV_BYTES, combined.length - IV_BYTES);
            return new String(plaintext, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException error) {
            throw new PiiCryptoException("Unable to decrypt PII field", error);
        }
    }
}
