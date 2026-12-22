package com.withlocksmith.sdk;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One of the agent's grants: names and ids, never a value.
 *
 * @param secretId the secret's id, for {@link RelayRequest}
 * @param publicId the secret's public id ({@code sec_...}), as the console shows it
 * @param secretName the secret's name
 * @param project the name of the secret's project
 * @param environment the name of the secret's environment
 * @param mode how the grant may be used, such as {@code relay}
 * @param expiresAt when the grant ends; null when it does not
 * @param allowedOrigin where the gateway sends the secret; null when it has no binding for it
 * @param currentVersion the secret's newest version, when known
 */
public record Grant(
        @JsonProperty("secret_id") String secretId,
        @JsonProperty("public_id") @Nullable String publicId,
        @JsonProperty("secret_name") String secretName,
        @JsonProperty("project") @Nullable String project,
        @JsonProperty("environment") @Nullable String environment,
        @JsonProperty("mode") String mode,
        @JsonProperty("expires_at") @Nullable Instant expiresAt,
        @JsonProperty("allowed_origin") @Nullable String allowedOrigin,
        @JsonProperty("current_version") @Nullable Long currentVersion) {}
