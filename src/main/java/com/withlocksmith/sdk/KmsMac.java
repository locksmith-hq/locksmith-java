package com.withlocksmith.sdk;

import org.jspecify.annotations.Nullable;

/**
 * A message authentication code.
 *
 * @param mac the MAC
 * @param keyVersion the key version used
 */
public record KmsMac(byte[] mac, @Nullable Integer keyVersion) {
    @Override
    public String toString() {
        return "KmsMac[mac=" + mac.length + " bytes" + ", keyVersion=" + keyVersion + "]";
    }
}
