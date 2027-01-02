package com.withlocksmith.sdk;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.type.TypeReference;
import com.withlocksmith.sdk.model.AgentToken;
import com.withlocksmith.sdk.model.AgentTokenRequest;
import com.withlocksmith.sdk.model.WorkloadTokenRequest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * What an agent calls: grants, relayed HTTP calls, cloud credentials and KMS, without ever holding
 * a stored secret.
 *
 * <p>The credential is exchanged for a short-lived agent token before a call when there is none or
 * it has less than 60 seconds left. A 401 from the gateway fails that call and drops the token, so
 * the next call exchanges again. Calls block, failures raise {@link LocksmithException}, nothing is
 * retried and no redirect is followed. Thread-safe; share one.
 */
public final class LocksmithAgent {
    static final String GATEWAY = "gateway";
    private static final String CONTROL_PLANE = "control plane";
    private static final String JSON = "application/json";

    /** The longest the gateway holds a question about an approval open. */
    private static final Duration MAX_APPROVAL_WAIT = Duration.ofSeconds(50);

    private final URI gatewayUrl;
    private final Transport gateway;
    private final HttpClient http;
    private final Supplier<Tokens.Token> tokens;
    private final Consumer<Tokens.Token> refused;
    private final String credential;
    private final AgentKms kms = new AgentKms(this::send);

    private LocksmithAgent(Builder builder) {
        this.gatewayUrl =
                Transport.baseUrl(
                        builder.url(builder.gatewayUrl, "LOCKSMITH_GATEWAY_URL"), "gatewayUrl");
        this.http = Transport.client(builder.httpClient);
        this.gateway = new Transport(GATEWAY, gatewayUrl, http, builder.timeout);

        Credential source = builder.credential;
        if (source == null) {
            String secret = builder.environment.apply("LOCKSMITH_ENROLLMENT_SECRET");
            if (secret == null || secret.isEmpty()) {
                throw new IllegalArgumentException(
                        "A credential is required: set one on the builder, or"
                                + " LOCKSMITH_ENROLLMENT_SECRET.");
            }
            source = Credential.enrollment(secret);
        }
        this.credential = source.name;
        if (source.exchangePath == null) {
            Supplier<String> given = source.value;
            this.tokens =
                    () ->
                            new Tokens.Token(
                                    Transport.notEmpty(given.get(), "agent token"), Instant.MAX);
            this.refused = token -> {};
        } else {
            URI controlPlane =
                    Transport.baseUrl(
                            builder.url(builder.controlPlaneUrl, "LOCKSMITH_CONTROL_PLANE_URL"),
                            "controlPlaneUrl");
            var transport = new Transport(CONTROL_PLANE, controlPlane, http, builder.timeout);
            Credential exchanged = source;
            var kept =
                    new Tokens(
                            () -> exchange(transport, exchanged), builder.clock, builder.timeout);
            this.tokens = kept::get;
            this.refused = kept::refused;
        }
    }

    /** Starts building an agent. What is not set comes from the environment. */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * An agent set up by {@code LOCKSMITH_GATEWAY_URL}, {@code LOCKSMITH_CONTROL_PLANE_URL} and
     * {@code LOCKSMITH_ENROLLMENT_SECRET}.
     */
    public static LocksmithAgent fromEnvironment() {
        return builder().build();
    }

    /**
     * Gets a token now if there is no fresh one, to check the credential up front. Optional: every
     * call does the same.
     */
    public void authenticate() {
        tokens.get();
    }

    /** The agent's grants that have not expired. */
    public GrantList listGrants() {
        GrantList list = read(new Call("GET", "/v1/grants"), new TypeReference<>() {});
        if (list.grants() == null) {
            throw Json.unexpected(GATEWAY);
        }
        return list;
    }

    /** Sends one HTTP call through the gateway, which adds the secret. */
    public RelayResponse relay(RelayRequest request) {
        String text = request.body == null ? null : text(request.body);
        boolean binary = request.body != null && text == null;
        var wire =
                new RelayWire(
                        request.secretId,
                        request.version,
                        request.method,
                        request.url,
                        request.headers.isEmpty()
                                ? null
                                : request.headers.stream()
                                        .map(h -> List.of(h.getKey(), h.getValue()))
                                        .toList(),
                        text,
                        binary ? request.body : null);
        RelayAnswer answer =
                read(new Call("POST", "/v1/relay").json(wire), new TypeReference<>() {});
        if (answer.status == null) {
            throw Json.unexpected(GATEWAY);
        }
        List<List<String>> headers = answer.headers == null ? List.of() : answer.headers;
        byte[] body = answer.bodyBase64;
        if (body == null) {
            body = (answer.body == null ? "" : answer.body).getBytes(StandardCharsets.UTF_8);
        }
        return new RelayResponse(
                answer.status,
                headers.stream()
                        .filter(pair -> pair.size() == 2)
                        .map(pair -> Map.entry(pair.get(0), pair.get(1)))
                        .toList(),
                body);
    }

    /** Short-lived AWS credentials from a grant. */
    public AwsCredentials awsCredentials(AwsCredentialsRequest request) {
        AwsAnswer answer =
                read(
                        new Call("POST", "/v1/aws/credentials").json(request),
                        new TypeReference<>() {});
        if (answer.accessKeyId == null
                || answer.secretAccessKey == null
                || answer.sessionToken == null
                || answer.expiration == null) {
            throw Json.unexpected(GATEWAY);
        }
        return new AwsCredentials(
                answer.accessKeyId,
                new SecretString(answer.secretAccessKey),
                new SecretString(answer.sessionToken),
                answer.expiration);
    }

    /** A short-lived Google Cloud access token from a grant. */
    public GcpCredentials gcpCredentials(GcpCredentialsRequest request) {
        GcpAnswer answer =
                read(
                        new Call("POST", "/v1/gcp/credentials").json(request),
                        new TypeReference<>() {});
        if (answer.accessToken == null
                || answer.serviceAccount == null
                || answer.expiresAt == null) {
            throw Json.unexpected(GATEWAY);
        }
        return new GcpCredentials(
                new SecretString(answer.accessToken), answer.serviceAccount, answer.expiresAt);
    }

    /**
     * Whether a person approved a call the gateway held. Once they did, make the same call again.
     *
     * @param approvalId the error's {@link LocksmithException#approvalId()}
     * @param wait how long the gateway may wait for a decision before it answers, up to 50 seconds,
     *     on top of the timeout; zero to answer at once
     */
    public ApprovalStatus approvalStatus(String approvalId, Duration wait) {
        var call = new Call("GET", "/v1/approvals/" + Call.segment(approvalId));
        long seconds = Math.min(wait.toSeconds(), MAX_APPROVAL_WAIT.toSeconds());
        if (seconds > 0) {
            call.query("wait", seconds);
            call.wait = Duration.ofSeconds(seconds);
        }
        ApprovalAnswer answer = read(call, new TypeReference<>() {});
        if (answer.status == null) {
            throw Json.unexpected(GATEWAY);
        }
        return answer.status;
    }

    /** KMS operations with the keys the agent has a grant on. */
    public AgentKms kms() {
        return kms;
    }

    /** The names of the MCP servers the agent may use through the gateway. */
    public List<String> listMcpUpstreams() {
        Upstreams answer = read(new Call("GET", "/v1/mcp/upstreams"), new TypeReference<>() {});
        if (answer.upstreams == null) {
            throw Json.unexpected(GATEWAY);
        }
        return answer.upstreams;
    }

    /**
     * The gateway's MCP endpoint. An MCP client reaches it with {@link #authorize} or {@link
     * #send}.
     */
    public URI mcpUrl() {
        return gateway.uri("/mcp");
    }

    /**
     * Adds a fresh agent token to a request that something else sends, such as an MCP client with a
     * request hook.
     *
     * @param request the request to add the header to
     * @param url where the request goes; anywhere but the gateway is refused
     */
    public void authorize(HttpRequest.Builder request, URI url) {
        checkOrigin(url);
        request.setHeader("Authorization", Transport.bearer(tokens.get().value));
    }

    /**
     * Sends a request to the gateway with a fresh agent token, for an HTTP or MCP client of your
     * own. The answer comes back as it is, whatever its status. There is no time limit but the
     * request's own, because MCP answers may stream.
     *
     * @throws IllegalArgumentException when the request goes anywhere but the gateway
     */
    public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException {
        checkOrigin(request.uri());
        Tokens.Token token = tokens.get();
        HttpRequest authorized =
                HttpRequest.newBuilder(request, (name, value) -> true)
                        .setHeader("Authorization", Transport.bearer(token.value))
                        .build();
        HttpResponse<T> response = http.send(authorized, handler);
        if (response.statusCode() == 401) {
            refused.accept(token);
        }
        return response;
    }

    @Override
    public String toString() {
        return "LocksmithAgent[gatewayUrl=" + gatewayUrl + ", credential=" + credential + "]";
    }

    private <T> T read(Call call, TypeReference<T> type) {
        return Json.read(GATEWAY, send(call), type);
    }

    private byte[] send(Call call) {
        Tokens.Token token = tokens.get();
        try {
            return gateway.send(call, JSON, token.value, token.value);
        } catch (LocksmithException e) {
            if (e.status() == 401) {
                refused.accept(token);
            }
            throw e;
        }
    }

    private void checkOrigin(URI url) {
        if (!origin(url).equals(origin(gatewayUrl))) {
            throw new IllegalArgumentException(
                    "Refused to send the agent token to another origin than the gateway.");
        }
    }

    private static String origin(URI url) {
        int port = url.getPort();
        if (port == -1) {
            port = "https".equalsIgnoreCase(url.getScheme()) ? 443 : 80;
        }
        return (url.getScheme() + "://" + url.getHost() + ":" + port).toLowerCase(Locale.ROOT);
    }

    private static Tokens.Minted exchange(Transport controlPlane, Credential credential) {
        String held = Transport.notEmpty(credential.value.get(), credential.name);
        Object body =
                credential.policy == null
                        ? AgentTokenRequest.builder().enrollmentSecret(held).build()
                        : WorkloadTokenRequest.builder()
                                .policy(credential.policy)
                                .token(held)
                                .build();
        // No Authorization header: the body is the credential.
        byte[] answer =
                controlPlane.send(
                        new Call("POST", credential.exchangePath).json(body), JSON, null, held);
        AgentToken token = Json.read(CONTROL_PLANE, answer, new TypeReference<>() {});
        if (token.accessToken() == null
                || token.accessToken().isEmpty()
                || token.expiresIn() <= 0) {
            throw Json.unexpected(CONTROL_PLANE);
        }
        return new Tokens.Minted(token.accessToken(), token.expiresIn());
    }

    /** The bytes as text, or null when they are not UTF-8. */
    private static @Nullable String text(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private record RelayWire(
            @JsonProperty("secret_id") String secretId,
            @JsonProperty("version") long version,
            @JsonProperty("method") String method,
            @JsonProperty("url") String url,
            @JsonProperty("headers") @Nullable List<List<String>> headers,
            @JsonProperty("body") @Nullable String body,
            @JsonProperty("body_base64") byte @Nullable [] bodyBase64) {}

    private record RelayAnswer(
            @JsonProperty("status") @Nullable Integer status,
            @JsonProperty("headers") @Nullable List<List<String>> headers,
            @JsonProperty("body") @Nullable String body,
            @JsonProperty("body_base64") byte @Nullable [] bodyBase64) {}

    private record AwsAnswer(
            @JsonProperty("AccessKeyId") @Nullable String accessKeyId,
            @JsonProperty("SecretAccessKey") @Nullable String secretAccessKey,
            @JsonProperty("SessionToken") @Nullable String sessionToken,
            @JsonProperty("Expiration") @Nullable Instant expiration) {}

    private record GcpAnswer(
            @JsonProperty("access_token") @Nullable String accessToken,
            @JsonProperty("service_account") @Nullable String serviceAccount,
            @JsonProperty("expires_at") @Nullable Instant expiresAt) {}

    private record ApprovalAnswer(@JsonProperty("status") @Nullable ApprovalStatus status) {}

    private record Upstreams(@JsonProperty("upstreams") @Nullable List<String> upstreams) {}

    /** What the agent signs in with. Without an exchange path the value is the agent token. */
    private static final class Credential {
        final String name;
        final @Nullable String exchangePath;
        final @Nullable String policy;
        final Supplier<String> value;

        Credential(
                String name,
                @Nullable String exchangePath,
                @Nullable String policy,
                Supplier<String> value) {
            this.name = name;
            this.exchangePath = exchangePath;
            this.policy = policy;
            this.value = value;
        }

        static Credential enrollment(String secret) {
            return new Credential("enrollment secret", "/v1/agent-tokens", null, () -> secret);
        }
    }

    /** Builds a {@link LocksmithAgent}. The last credential set is the one used. */
    public static final class Builder {
        Clock clock = Clock.systemUTC();
        Function<String, @Nullable String> environment = System::getenv;
        private @Nullable URI gatewayUrl;
        private @Nullable URI controlPlaneUrl;
        private @Nullable Credential credential;
        private @Nullable HttpClient httpClient;
        private Duration timeout = Transport.DEFAULT_TIMEOUT;

        private Builder() {}

        /** The gateway's address. Unset: {@code LOCKSMITH_GATEWAY_URL}. */
        public Builder gatewayUrl(String url) {
            this.gatewayUrl = URI.create(url);
            return this;
        }

        /**
         * The control plane's address, where tokens are exchanged. Unset: {@code
         * LOCKSMITH_CONTROL_PLANE_URL}. Not needed with an agent token.
         */
        public Builder controlPlaneUrl(String url) {
            this.controlPlaneUrl = URI.create(url);
            return this;
        }

        /** Sign in with an enrollment secret. */
        public Builder enrollmentSecret(String secret) {
            this.credential =
                    Credential.enrollment(Transport.notEmpty(secret, "enrollment secret"));
            return this;
        }

        /** Sign in with an OIDC token from CI, Kubernetes or a cloud. */
        public Builder workloadIdentity(String policy, String oidcToken) {
            Transport.notEmpty(oidcToken, "OIDC token");
            return workloadIdentity(policy, () -> oidcToken);
        }

        /**
         * Sign in with an OIDC token from CI, Kubernetes or a cloud.
         *
         * @param policy the workload policy's id ({@code lsw_...})
         * @param oidcToken where to get a fresh OIDC token; asked before each exchange
         */
        public Builder workloadIdentity(String policy, Supplier<String> oidcToken) {
            Transport.notEmpty(policy, "workload policy");
            this.credential =
                    new Credential("OIDC token", "/v1/workload-tokens", policy, oidcToken);
            return this;
        }

        /** Use an agent token made elsewhere. The client cannot renew it. */
        public Builder agentToken(String token) {
            Transport.notEmpty(token, "agent token");
            return agentToken(() -> token);
        }

        /** Use an agent token that something else keeps fresh; asked before every call. */
        public Builder agentToken(Supplier<String> token) {
            this.credential = new Credential("agent token", null, null, token);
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

        /** The agent. */
        public LocksmithAgent build() {
            return new LocksmithAgent(this);
        }

        private @Nullable URI url(@Nullable URI set, String variable) {
            String value = environment.apply(variable);
            return set != null || value == null || value.isEmpty() ? set : URI.create(value);
        }
    }
}
