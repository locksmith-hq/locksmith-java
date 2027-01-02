package com.withlocksmith.sdk;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * Which Google Cloud access token to ask for. Start from {@link #forSecret}.
 *
 * @param secretId the secret that holds the base credential
 * @param durationSecs how long it should work; the gateway's default is 15 minutes
 */
public record GcpCredentialsRequest(
        @JsonProperty("secret_id") @Nullable String secretId,
        @JsonProperty("duration_secs") @Nullable Long durationSecs) {
    /** A token made from a secret that holds a base credential. */
    public static GcpCredentialsRequest forSecret(String secretId) {
        return new GcpCredentialsRequest(secretId, null);
    }

    /** The same request with a lifetime. The grant and the binding may shorten it. */
    public GcpCredentialsRequest withDuration(Duration duration) {
        return new GcpCredentialsRequest(secretId, duration.toSeconds());
    }
}
