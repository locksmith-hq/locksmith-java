package com.withlocksmith.sdk;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Objects;

/** A secret value that prints, and serializes to JSON, as {@code [REDACTED]}. */
public final class SecretString {
    static final String REDACTED = "[REDACTED]";

    private final String value;

    /** Wraps a value. */
    public SecretString(String value) {
        this.value = Objects.requireNonNull(value);
    }

    /** The value itself. Keep it out of logs. */
    public String reveal() {
        return value;
    }

    @Override
    @JsonValue
    public String toString() {
        return REDACTED;
    }
}
