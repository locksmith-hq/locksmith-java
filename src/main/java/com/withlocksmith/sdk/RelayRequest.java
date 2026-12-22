package com.withlocksmith.sdk;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** One HTTP call for the gateway to send with a granted secret added. */
public final class RelayRequest {
    final String secretId;
    final long version;
    final String method;
    final String url;
    final List<Map.Entry<String, String>> headers;
    final byte @Nullable [] body;

    private RelayRequest(Builder builder) {
        this.secretId = builder.secretId;
        this.version = builder.version;
        this.method = builder.method;
        this.url = builder.url;
        this.headers = List.copyOf(builder.headers);
        this.body = builder.body;
    }

    /**
     * Starts a request.
     *
     * @param secretId the grant's secret
     * @param version the version of the secret to use, such as {@link Grant#currentVersion()}
     * @param method the HTTP method
     * @param url the address to call; its origin must be the one the secret is bound to
     */
    public static Builder builder(String secretId, long version, String method, String url) {
        return new Builder(secretId, version, method, url);
    }

    @Override
    public String toString() {
        return "RelayRequest[secretId=%s, version=%d, method=%s, headers=%d, body=%d bytes]"
                .formatted(
                        secretId, version, method, headers.size(), body == null ? 0 : body.length);
    }

    /** Builds a {@link RelayRequest}. */
    public static final class Builder {
        private final String secretId;
        private final long version;
        private final String method;
        private final String url;
        private final List<Map.Entry<String, String>> headers = new ArrayList<>();
        private byte @Nullable [] body;

        private Builder(String secretId, long version, String method, String url) {
            this.secretId = secretId;
            this.version = version;
            this.method = method;
            this.url = url;
        }

        /** Adds a header. The gateway adds the credential itself and refuses one from the agent. */
        public Builder header(String name, String value) {
            headers.add(Map.entry(name, value));
            return this;
        }

        /** The body as text, sent as UTF-8. */
        public Builder body(String text) {
            return body(text.getBytes(StandardCharsets.UTF_8));
        }

        /** The body. The upstream gets exactly these bytes. */
        public Builder body(byte[] bytes) {
            this.body = bytes.clone();
            return this;
        }

        /** The request. */
        public RelayRequest build() {
            return new RelayRequest(this);
        }
    }
}
