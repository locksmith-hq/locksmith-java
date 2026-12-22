package com.withlocksmith.sdk;

import org.jspecify.annotations.Nullable;

/**
 * The result of an encryption.
 *
 * @param ciphertext the ciphertext, to store
 * @param keyVersion the key version used
 * @param sourceKeyVersion after a re-encryption, the version that made the old ciphertext
 */
public record KmsCiphertext(
        byte[] ciphertext, @Nullable Integer keyVersion, @Nullable Integer sourceKeyVersion) {
    @Override
    public String toString() {
        return "KmsCiphertext[ciphertext="
                + ciphertext.length
                + " bytes"
                + ", keyVersion="
                + keyVersion
                + ", sourceKeyVersion="
                + sourceKeyVersion
                + "]";
    }
}
