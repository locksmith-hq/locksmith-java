package com.withlocksmith.sdk;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.core.type.TypeReference;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * The management API, called with an API key or a person's access token. One method per operation;
 * calls block, and failures raise {@link LocksmithException}. Thread-safe.
 */
// Jackson would call every getX() operation if a client ended up in an object being logged.
@JsonAutoDetect(
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE)
public final class LocksmithManagement extends ManagementOperations {
    private static final String API = "control plane";

    private final Transport transport;
    private final Supplier<String> token;
    private final @Nullable String orgId;
    private final URI baseUrl;

    private LocksmithManagement(Builder builder, Supplier<String> token) {
        this.baseUrl = Transport.baseUrl(builder.baseUrl, "baseUrl");
        this.transport =
                new Transport(API, baseUrl, Transport.client(builder.httpClient), builder.timeout);
        this.token = token;
        this.orgId = builder.orgId;
    }

    /** Starts building a client. The base URL is required, and so is an API key or a token. */
    public static Builder builder() {
        return new Builder();
    }

    @Override
    <T> T json(Call call, TypeReference<T> type) {
        return Json.read(API, bytes(call, "application/json"), type);
    }

    @Override
    void none(Call call) {
        bytes(call, "application/json");
    }

    @Override
    byte[] bytes(Call call, String accept) {
        if (call.anonymous) {
            return transport.send(call, accept, null, null);
        }
        String bearer = Transport.notEmpty(token.get(), "token");
        return transport.send(call, accept, bearer, bearer, orgId);
    }

    @Override
    public String toString() {
        return "LocksmithManagement[baseUrl=" + baseUrl + ", orgId=" + orgId + "]";
    }

    /** Builds a {@link LocksmithManagement}. */
    public static final class Builder {
        Function<String, @Nullable String> environment = System::getenv;
        private @Nullable URI baseUrl;
        private @Nullable Supplier<String> token;
        private @Nullable String orgId;
        private @Nullable HttpClient httpClient;
        private Duration timeout = Transport.DEFAULT_TIMEOUT;

        private Builder() {}

        /** The control plane's address. */
        public Builder baseUrl(String url) {
            this.baseUrl = URI.create(url);
            return this;
        }

        /**
         * An API key, or a person's access token. Unset: the API key in {@code LOCKSMITH_API_KEY}.
         */
        public Builder token(String token) {
            Transport.notEmpty(token, "token");
            return token(() -> token);
        }

        /** Where to get the person's access token; asked before every call. */
        public Builder token(Supplier<String> token) {
            this.token = token;
            return this;
        }

        /** The workspace to act in, sent as {@code X-Locksmith-Org}. */
        public Builder orgId(String orgId) {
            this.orgId = orgId;
            return this;
        }

        /** The HTTP client to send with. It must not follow redirects. */
        public Builder httpClient(HttpClient httpClient) {
            this.httpClient = httpClient;
            return this;
        }

        /** How long a call may take; 30 seconds by default. */
        public Builder timeout(Duration timeout) {
            this.timeout = Transport.timeout(timeout);
            return this;
        }

        /** The client. */
        public LocksmithManagement build() {
            Supplier<String> token = this.token;
            if (token == null) {
                String key = environment.apply("LOCKSMITH_API_KEY");
                if (key == null || key.isEmpty()) {
                    throw new IllegalArgumentException(
                            "An API key or a token is required: call token(), or set"
                                    + " LOCKSMITH_API_KEY.");
                }
                token = () -> key;
            }
            return new LocksmithManagement(this, token);
        }
    }
}
