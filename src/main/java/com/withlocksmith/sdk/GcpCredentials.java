package com.withlocksmith.sdk;

import java.time.Instant;

/**
 * A short-lived Google Cloud access token.
 *
 * @param accessToken the bearer token for Google Cloud APIs
 * @param serviceAccount the service account it acts as
 * @param expiresAt when it stops working
 */
public record GcpCredentials(SecretString accessToken, String serviceAccount, Instant expiresAt) {}
