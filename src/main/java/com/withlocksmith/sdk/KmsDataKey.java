package com.withlocksmith.sdk;

import com.fasterxml.jackson.annotation.JsonIgnore;
import org.jspecify.annotations.Nullable;

/**
 * A new data key: encrypt locally with the plaintext and drop it, store the ciphertext and decrypt
 * it later. Its text and JSON forms leave the plaintext out.
 *
 * @param plaintext the key
 * @param ciphertext the key, encrypted with the KMS key
 * @param keyVersion the key version used
 */
public record KmsDataKey(
        @JsonIgnore byte[] plaintext, byte[] ciphertext, @Nullable Integer keyVersion) {
    @Override
    public String toString() {
        return "KmsDataKey[plaintext=[REDACTED]"
                + ", ciphertext="
                + ciphertext.length
                + " bytes"
                + ", keyVersion="
                + keyVersion
                + "]";
    }
}
