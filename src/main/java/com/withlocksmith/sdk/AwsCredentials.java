package com.withlocksmith.sdk;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Short-lived AWS credentials.
 *
 * @param accessKeyId the access key id
 * @param secretAccessKey the secret access key
 * @param sessionToken the session token
 * @param expiration when they stop working
 */
public record AwsCredentials(
        String accessKeyId,
        SecretString secretAccessKey,
        SecretString sessionToken,
        Instant expiration) {
    /**
     * The credentials, secrets included, as the AWS CLI's {@code credential_process} wants them.
     * Write it only to the process that asked for it.
     */
    @JsonIgnore
    public String toCredentialProcessJson() {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("Version", 1);
        document.put("AccessKeyId", accessKeyId);
        document.put("SecretAccessKey", secretAccessKey.reveal());
        document.put("SessionToken", sessionToken.reveal());
        document.put("Expiration", expiration.truncatedTo(ChronoUnit.SECONDS));
        return new String(Json.write(document), StandardCharsets.UTF_8);
    }
}
