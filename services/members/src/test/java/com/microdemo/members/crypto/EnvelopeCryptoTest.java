package com.microdemo.members.crypto;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EnvelopeCryptoTest {

    private static final PiiData PII = new PiiData("ada@example.test", "+1-555-0199", "42 Analytical Engine Way");

    @Test
    void encryptsEachFieldWithFreshDataKeyAndRoundTrips() {
        StubVault vault = new StubVault();
        EnvelopeCrypto crypto = new EnvelopeCrypto(vault);

        EncryptedPii first = crypto.encrypt(PII);
        EncryptedPii second = crypto.encrypt(PII);

        assertThat(first.wrappedKey()).startsWith("vault:v1:");
        assertThat(first.emailCiphertext()).isNotEqualTo(second.emailCiphertext());
        assertThat(first.wrappedKey()).isNotEqualTo(second.wrappedKey());
        assertThat(first.emailCiphertext()).doesNotContain(PII.email());
        assertThat(first.phoneCiphertext()).doesNotContain(PII.phone());
        assertThat(first.addressCiphertext()).doesNotContain(PII.address());
        assertThat(vault.encryptCalls.get()).isEqualTo(2);

        assertThat(crypto.decrypt(first)).isEqualTo(PII);
        assertThat(crypto.decrypt(second)).isEqualTo(PII);
        assertThat(vault.decryptCalls.get()).isEqualTo(2);
    }

    @Test
    void tamperedCiphertextFailsAuthentication() {
        EnvelopeCrypto crypto = new EnvelopeCrypto(new StubVault());
        EncryptedPii encrypted = crypto.encrypt(PII);

        byte[] bytes = Base64.getDecoder().decode(encrypted.emailCiphertext());
        bytes[bytes.length - 1] ^= 0x01;
        String tampered = Base64.getEncoder().encodeToString(bytes);
        EncryptedPii modified = new EncryptedPii(
                encrypted.wrappedKey(), tampered, encrypted.phoneCiphertext(), encrypted.addressCiphertext());

        assertThatThrownBy(() -> crypto.decrypt(modified))
                .isInstanceOf(PiiCryptoException.class)
                .hasMessageContaining("decrypt");
    }

    @Test
    void fieldFromAnotherRecordFailsBecauseDataKeysDiffer() {
        EnvelopeCrypto crypto = new EnvelopeCrypto(new StubVault());
        EncryptedPii first = crypto.encrypt(PII);
        EncryptedPii second = crypto.encrypt(PII);

        EncryptedPii mixed = new EncryptedPii(
                first.wrappedKey(), second.emailCiphertext(), first.phoneCiphertext(), first.addressCiphertext());

        assertThatThrownBy(() -> crypto.decrypt(mixed)).isInstanceOf(PiiCryptoException.class);
    }

    @Test
    void rejectsMalformedRecordsAndInvalidEncodings() {
        EnvelopeCrypto crypto = new EnvelopeCrypto(new StubVault());

        assertThatThrownBy(() -> crypto.encrypt(null)).isInstanceOf(PiiCryptoException.class);
        assertThatThrownBy(() -> crypto.encrypt(new PiiData(null, "1", "2")))
                .isInstanceOf(PiiCryptoException.class);
        assertThatThrownBy(() -> crypto.decrypt(null)).isInstanceOf(PiiCryptoException.class);
        assertThatThrownBy(() -> crypto.decrypt(new EncryptedPii(null, "a", "b", "c")))
                .isInstanceOf(PiiCryptoException.class);
        assertThatThrownBy(() -> crypto.decrypt(new EncryptedPii("vault:v1:x", "!!!", "b", "c")))
                .isInstanceOf(PiiCryptoException.class);
        assertThatThrownBy(() -> crypto.decrypt(new EncryptedPii("vault:v1:x", "AAAA", "b", "c")))
                .isInstanceOf(PiiCryptoException.class);
    }

    @Test
    void surfacesVaultFailures() {
        StubVault vault = new StubVault();
        EnvelopeCrypto crypto = new EnvelopeCrypto(vault);
        vault.fail = true;

        assertThatThrownBy(() -> crypto.encrypt(PII)).isInstanceOf(PiiCryptoException.class);

        vault.fail = false;
        EncryptedPii encrypted = crypto.encrypt(PII);
        vault.fail = true;
        assertThatThrownBy(() -> crypto.decrypt(encrypted)).isInstanceOf(PiiCryptoException.class);
    }

    @Test
    void rejectsWrongLengthDataKeyFromVault() {
        VaultTransitClient shortKey = new VaultTransitClient() {
            @Override
            public String encrypt(String plaintextBase64) {
                return "vault:v1:short";
            }

            @Override
            public String decrypt(String ciphertext) {
                return Base64.getEncoder().encodeToString(new byte[16]);
            }
        };
        EnvelopeCrypto crypto = new EnvelopeCrypto(shortKey);
        EncryptedPii encrypted = crypto.encrypt(PII);
        assertThatThrownBy(() -> crypto.decrypt(encrypted))
                .isInstanceOf(PiiCryptoException.class)
                .hasMessageContaining("length");
    }

    private static final class StubVault implements VaultTransitClient {
        final AtomicInteger encryptCalls = new AtomicInteger();
        final AtomicInteger decryptCalls = new AtomicInteger();
        boolean fail;

        @Override
        public String encrypt(String plaintextBase64) {
            if (fail) {
                throw new PiiCryptoException("vault unavailable");
            }
            encryptCalls.incrementAndGet();
            String wrapped = Base64.getEncoder().encodeToString(plaintextBase64.getBytes(StandardCharsets.UTF_8));
            return "vault:v1:" + wrapped;
        }

        @Override
        public String decrypt(String ciphertext) {
            if (fail) {
                throw new PiiCryptoException("vault unavailable");
            }
            decryptCalls.incrementAndGet();
            if (ciphertext == null || !ciphertext.startsWith("vault:v1:")) {
                throw new PiiCryptoException("cannot decrypt");
            }
            try {
                return new String(Base64.getDecoder().decode(ciphertext.substring("vault:v1:".length())),
                        StandardCharsets.UTF_8);
            } catch (IllegalArgumentException error) {
                throw new PiiCryptoException("cannot decrypt", error);
            }
        }
    }
}
