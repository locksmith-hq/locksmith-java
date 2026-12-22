package com.withlocksmith.sdk;

import org.jspecify.annotations.Nullable;

/**
 * A signature.
 *
 * @param signature the signature
 * @param keyVersion the key version used
 */
public record KmsSignature(byte[] signature, @Nullable Integer keyVersion) {
    @Override
    public String toString() {
        return "KmsSignature[signature="
                + signature.length
                + " bytes"
                + ", keyVersion="
                + keyVersion
                + "]";
    }
}
