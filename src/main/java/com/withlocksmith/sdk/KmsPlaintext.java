package com.withlocksmith.sdk;

import com.fasterxml.jackson.annotation.JsonIgnore;
import org.jspecify.annotations.Nullable;

/**
 * The result of a decryption. Its text and JSON forms leave the plaintext out.
 *
 * @param plaintext the plaintext
 * @param keyVersion the key version used
 */
public record KmsPlaintext(@JsonIgnore byte[] plaintext, @Nullable Integer keyVersion) {
    @Override
    public String toString() {
        return "KmsPlaintext[plaintext=[REDACTED]" + ", keyVersion=" + keyVersion + "]";
    }
}
