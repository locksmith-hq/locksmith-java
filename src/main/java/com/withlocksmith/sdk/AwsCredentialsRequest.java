package com.withlocksmith.sdk;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * Which AWS credentials to ask for. Start from {@link #forRole} or {@link #forSecret}.
 *
 * @param roleArn the role to assume
 * @param secretId the secret that holds the base credential
 * @param durationSecs how long they should work; the gateway's default is 15 minutes
 */
public record AwsCredentialsRequest(
        @JsonProperty("role_arn") @Nullable String roleArn,
        @JsonProperty("secret_id") @Nullable String secretId,
        @JsonProperty("duration_secs") @Nullable Long durationSecs) {
    /** Credentials for a role. */
    public static AwsCredentialsRequest forRole(String roleArn) {
        return new AwsCredentialsRequest(roleArn, null, null);
    }

    /** Credentials made from a secret that holds a base credential. */
    public static AwsCredentialsRequest forSecret(String secretId) {
        return new AwsCredentialsRequest(null, secretId, null);
    }

    /** The same request with a lifetime. The grant and the binding may shorten it. */
    public AwsCredentialsRequest withDuration(Duration duration) {
        return new AwsCredentialsRequest(roleArn, secretId, duration.toSeconds());
    }
}
