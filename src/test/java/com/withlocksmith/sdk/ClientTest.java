package com.withlocksmith.sdk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.withlocksmith.sdk.model.Agent;
import com.withlocksmith.sdk.model.ListAgentsQuery;
import com.withlocksmith.sdk.model.ProjectRole;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Behaviour the shared scenarios do not reach: concurrency, clocks, encodings, failures. */
class ClientTest {
    private static final String NO_GRANTS = "{\"agent_id\":\"a\",\"grants\":[]}";

    private record Answer(int status, String body) {}

    private interface Respond {
        Answer to(Seen request) throws Exception;
    }

    private record Seen(String path, String authorization, String accept, String body) {
        boolean isExchange() {
            return path.equals("/v1/agent-tokens");
        }
    }

    private final List<Seen> seen = Collections.synchronizedList(new ArrayList<>());
    private final MovingClock clock = new MovingClock();
    private volatile Respond respond;
    private HttpServer server;
    private String url;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(
                Executors.newCachedThreadPool(task -> {
                    var thread = new Thread(task);
                    thread.setDaemon(true);
                    return thread;
                }));
        server.createContext("/", this::handle);
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            var request =
                    new Seen(
                            exchange.getRequestURI().toString(),
                            headers.getFirst("Authorization"),
                            headers.getFirst("Accept"),
                            new String(
                                    exchange.getRequestBody().readAllBytes(),
                                    StandardCharsets.UTF_8));
            seen.add(request);
            Answer answer = respond.to(request);
            byte[] body = answer.body.getBytes(StandardCharsets.ISO_8859_1);
            exchange.sendResponseHeaders(answer.status, body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    private static Answer ok(String body) {
        return new Answer(200, body);
    }

    /** {@code expires_at} is wrong on purpose: only {@code expires_in} counts. */
    private static Answer token(int expiresIn) {
        return ok(
                "{\"access_token\":\"tok\",\"token_type\":\"Bearer\",\"expires_in\":"
                        + expiresIn
                        + ",\"expires_at\":\"2000-01-01T00:00:00Z\"}");
    }

    private void gatewayAnswers(String body) {
        respond = request -> request.isExchange() ? token(900) : ok(body);
    }

    private long calls(String path) {
        return seen.stream().filter(request -> request.path.equals(path)).count();
    }

    @Test
    void aGatewayRefusalSaysWhyWithoutTheToken() {
        String why = "this secret can only be used on https://api.example.com";
        respond =
                request ->
                        request.isExchange()
                                ? token(900)
                                : new Answer(
                                        403,
                                        "{\"error\":\"no_grant\",\"message\":\""
                                                + why
                                                + " (tok)\",\"request_id\":\"r1\"}");

        var refused = assertThrows(LocksmithException.class, () -> agent().listGrants());

        String expected = why + " (" + SecretString.REDACTED + ")";
        assertEquals("no_grant", refused.error());
        assertEquals(expected, refused.detail());
        assertTrue(
                refused.getMessage().endsWith("(no_grant): " + expected + " [request r1]"),
                refused.getMessage());
    }

    private LocksmithAgent.Builder builder() {
        var builder = LocksmithAgent.builder();
        builder.environment = Map.<String, String>of()::get;
        builder.clock = clock;
        return builder;
    }

    private LocksmithAgent agent() {
        return builder()
                .gatewayUrl(url)
                .controlPlaneUrl(url)
                .enrollmentSecret("lse_fake-secret")
                .build();
    }

    private LocksmithManagement.Builder management() {
        return LocksmithManagement.builder().baseUrl(url).token("person-token");
    }

    private static final class MovingClock extends Clock {
        volatile Instant now = Instant.parse("2030-01-01T00:00:00Z");

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    @Test
    void concurrentCallersShareOneExchange() {
        respond =
                request -> {
                    if (!request.isExchange()) {
                        return ok(NO_GRANTS);
                    }
                    Thread.sleep(200);
                    return token(900);
                };
        var agent = agent();
        var pool = Executors.newFixedThreadPool(8);
        try {
            var calls = new ArrayList<CompletableFuture<?>>();
            for (int i = 0; i < 8; i++) {
                calls.add(CompletableFuture.supplyAsync(agent::listGrants, pool));
            }
            calls.forEach(CompletableFuture::join);
        } finally {
            pool.shutdown();
        }
        assertEquals(1, calls("/v1/agent-tokens"));
        assertEquals(8, calls("/v1/grants"));
    }

    @Test
    void anInterruptedCallerDoesNotStopTheSharedExchange() throws Exception {
        var release = new CountDownLatch(1);
        respond =
                request -> {
                    if (!request.isExchange()) {
                        return ok(NO_GRANTS);
                    }
                    release.await();
                    return token(900);
                };
        var agent = agent();
        var stopped = new CompletableFuture<Throwable>();
        var first =
                new Thread(() -> {
                    try {
                        agent.listGrants();
                        stopped.complete(null);
                    } catch (LocksmithException e) {
                        stopped.complete(
                                Thread.currentThread().isInterrupted() ? e.getCause() : null);
                    }
                });
        first.start();
        while (calls("/v1/agent-tokens") == 0) {
            Thread.sleep(5);
        }
        var second = CompletableFuture.supplyAsync(agent::listGrants);
        first.interrupt();
        assertInstanceOf(InterruptedException.class, stopped.get());
        release.countDown();
        second.get();
        assertEquals(1, calls("/v1/agent-tokens"));
    }

    @Test
    void exchangesAgainWithLessThanSixtySecondsLeft() {
        respond = request -> request.isExchange() ? token(120) : ok(NO_GRANTS);
        var agent = agent();
        var start = clock.now;
        agent.listGrants();
        clock.now = start.plusSeconds(59);
        agent.listGrants();
        assertEquals(1, calls("/v1/agent-tokens"));
        clock.now = start.plusSeconds(61);
        agent.listGrants();
        assertEquals(2, calls("/v1/agent-tokens"));
    }

    @Test
    void aFailedExchangeIsTriedAgainByTheNextCall() {
        var exchanges = new AtomicInteger();
        respond = request -> exchanges.getAndIncrement() == 0 ? new Answer(503, "") : token(900);
        var agent = agent();
        assertEquals(503, assertThrows(LocksmithException.class, agent::authenticate).status());
        agent.authenticate();
        agent.authenticate();
        assertEquals(2, exchanges.get());
    }

    @Test
    void anExchangeThatHangsTimesOut() {
        respond = request -> ok(NO_GRANTS);
        var agent =
                builder()
                        .gatewayUrl(url)
                        .controlPlaneUrl(url)
                        .timeout(Duration.ofMillis(100))
                        .workloadIdentity(
                                "lsw_a",
                                () -> {
                                    try {
                                        Thread.sleep(10_000);
                                    } catch (InterruptedException e) {
                                        Thread.currentThread().interrupt();
                                    }
                                    return "late";
                                })
                        .build();
        assertTrue(assertThrows(LocksmithException.class, agent::listGrants).isTimeout());
        assertTrue(seen.isEmpty());
    }

    @Test
    void aGivenTokenIsAskedForEachCallAndNeverExchanged() {
        respond = request -> ok(NO_GRANTS);
        var count = new AtomicInteger();
        var agent =
                builder()
                        .gatewayUrl(url)
                        .agentToken(() -> "given-" + count.incrementAndGet())
                        .build();
        agent.listGrants();
        agent.listGrants();
        assertEquals(
                List.of("Bearer given-1", "Bearer given-2"),
                seen.stream().map(Seen::authorization).toList());
    }

    @Test
    void settingsComeFromTheEnvironment() {
        gatewayAnswers(NO_GRANTS);
        var builder = LocksmithAgent.builder();
        builder.environment =
                Map.of(
                                "LOCKSMITH_GATEWAY_URL", url,
                                "LOCKSMITH_CONTROL_PLANE_URL", url,
                                "LOCKSMITH_ENROLLMENT_SECRET", "lse_env")
                        ::get;
        builder.build().listGrants();
        assertTrue(seen.get(0).body.contains("lse_env"));
    }

    @Test
    void theApiKeyComesFromTheEnvironmentUnlessATokenIsGiven() {
        respond = request -> ok("{\"items\":[]}");
        var builder = LocksmithManagement.builder().baseUrl(url);
        builder.environment = Map.of("LOCKSMITH_API_KEY", "lsuk_env")::get;
        var client = builder.build();
        client.listAgents(ListAgentsQuery.builder().build());
        builder.token("person").build().listAgents(ListAgentsQuery.builder().build());
        assertEquals(
                List.of("Bearer lsuk_env", "Bearer person"),
                seen.stream().map(Seen::authorization).toList());
        assertFalse(client.toString().contains("lsuk_"));
    }

    @Test
    void theTokenGoesToTheGatewayOnly() throws Exception {
        var status = new AtomicInteger(401);
        respond = request -> request.isExchange() ? token(900) : new Answer(status.get(), "{}");
        var agent = agent();
        var request = HttpRequest.newBuilder(agent.mcpUrl()).build();
        var text = HttpResponse.BodyHandlers.ofString();

        assertEquals(401, agent.send(request, text).statusCode());
        status.set(200);
        assertEquals(200, agent.send(request, text).statusCode());
        assertEquals(2, calls("/v1/agent-tokens")); // the 401 dropped the first token
        assertEquals("Bearer tok", seen.get(1).authorization);

        var hooked = HttpRequest.newBuilder(agent.mcpUrl());
        agent.authorize(hooked, agent.mcpUrl());
        assertEquals(
                "Bearer tok", hooked.build().headers().firstValue("Authorization").orElseThrow());

        int before = seen.size();
        for (String other :
                List.of(
                        "http://other.test/mcp",
                        url.replace("http:", "https:") + "/mcp",
                        "http://127.0.0.1:1/mcp",
                        "http://127.0.0.1@other.test/mcp")) {
            var elsewhere = HttpRequest.newBuilder(URI.create(url)).uri(URI.create(other));
            assertThrows(IllegalArgumentException.class, () -> agent.send(elsewhere.build(), text));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> agent.authorize(elsewhere, URI.create(other)));
        }
        assertEquals(before, seen.size());
    }

    @Test
    void relaySendsTextAsTextAndOtherBytesAsBase64() throws IOException {
        gatewayAnswers("{\"status\":201,\"headers\":[[\"x-a\",\"1\"]],\"body\":\"ok\"}");
        var agent = agent();
        var request = RelayRequest.builder("s", 1, "POST", "https://example.test/");
        var response = agent.relay(request.body("h\u00e9llo").build());
        assertEquals(201, response.status());
        assertEquals("1", response.header("X-A").orElseThrow());
        assertEquals("ok", response.text());

        var text = Json.MAPPER.readTree(seen.get(1).body);
        assertEquals("h\u00e9llo", text.path("body").asText());
        assertFalse(text.has("body_base64") || text.has("headers"));

        agent.relay(request.body(new byte[] {(byte) 0xff, 0}).build());
        var binary = Json.MAPPER.readTree(seen.get(2).body);
        assertEquals("/wA=", binary.path("body_base64").asText());
        assertFalse(binary.has("body"));
    }

    @Test
    void anEchoedCredentialIsTakenOutOfErrors() {
        respond =
                request ->
                        new Answer(
                                403,
                                "{\"detail\":\"bad lse_fake-secret "
                                        + request.authorization
                                        + "\"}");
        var exchange = assertThrows(LocksmithException.class, agent()::listGrants);
        assertEquals("bad [REDACTED] null", exchange.detail());
        var client = management().build();
        var call = assertThrows(LocksmithException.class, () -> client.getAgent("agt_a"));
        assertEquals("bad lse_fake-secret Bearer [REDACTED]", call.detail());
    }

    @Test
    void aTokenThatCannotBeAHeaderIsNotQuoted() {
        var client = management().token(() -> "person\ntoken").build();
        var error = assertThrows(IllegalArgumentException.class, () -> client.getAgent("agt_a"));
        assertFalse(trace(error).contains("person"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "null",
                "not json CANARY",
                "{\"plaintext\":\"not base64 CANARY!\",\"valid\":\"CANARY\"}"
            })
    void anUnexpectedAnswerIsAnErrorThatDoesNotQuoteIt(String answer) {
        gatewayAnswers(answer);
        var kms = agent().kms();
        var one = new byte[] {1};
        for (var error :
                List.of(
                        assertThrows(LocksmithException.class, () -> kms.decrypt("kms_a", one)),
                        assertThrows(LocksmithException.class, () -> kms.verify("kms_a", one, one)),
                        assertThrows(
                                LocksmithException.class,
                                () -> agent().approvalStatus("apv_a", Duration.ZERO)),
                        assertThrows(
                                LocksmithException.class,
                                () ->
                                        agent().gcpCredentials(
                                                        GcpCredentialsRequest.forSecret("sec_a"))),
                        assertThrows(LocksmithException.class, agent()::listGrants))) {
            assertFalse(trace(error).contains("CANARY"));
        }
    }

    @Test
    void idsStayInTheirPathSegment() {
        gatewayAnswers("{\"signature\":\"AQ==\"}");
        var kms = agent().kms();
        kms.sign("a/../b c", new byte[] {1});
        assertEquals(1, calls("/v1/kms/keys/a%2F..%2Fb%20c/sign"));
        for (String id : List.of("", ".", "..")) {
            assertThrows(IllegalArgumentException.class, () -> kms.sign(id, new byte[] {1}));
            assertThrows(
                    IllegalArgumentException.class, () -> management().build().deleteAgent(id));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> agent().approvalStatus(id, Duration.ZERO));
        }
    }

    @Test
    void timeoutsAndNetworkFailuresAreLocksmithExceptions() {
        respond =
                request -> {
                    Thread.sleep(2_000);
                    return ok("{}");
                };
        var slow = management().timeout(Duration.ofMillis(50)).build();
        var timeout = assertThrows(LocksmithException.class, () -> slow.getAgent("agt_a"));
        assertTrue(timeout.isTimeout());
        assertEquals(0, timeout.status());

        server.stop(0);
        var gone = management().build();
        var network = assertThrows(LocksmithException.class, () -> gone.getAgent("agt_a"));
        assertFalse(network.isTimeout());
        assertInstanceOf(IOException.class, network.getCause());
    }

    @Test
    void theWaitForAnApprovalIsAddedToTheTimeout() {
        respond =
                request -> {
                    Thread.sleep(300);
                    return ok("{\"status\":\"waiting\"}");
                };
        var hurried =
                builder().gatewayUrl(url).agentToken("tok").timeout(Duration.ofMillis(50)).build();
        assertEquals(
                ApprovalStatus.WAITING, hurried.approvalStatus("apv_a", Duration.ofSeconds(5)));
        var timeout =
                assertThrows(
                        LocksmithException.class,
                        () -> hurried.approvalStatus("apv_a", Duration.ZERO));
        assertTrue(timeout.isTimeout());
        assertEquals(1, calls("/v1/approvals/apv_a?wait=5"));
        assertEquals(1, calls("/v1/approvals/apv_a"));
    }

    @Test
    void aRepeatedCursorIsAnError() {
        var pages = new AtomicInteger();
        var stream =
                Paging.<Agent>stream(
                        cursor -> new Page<>(List.of(), "c" + pages.getAndIncrement() % 2));
        assertThrows(LocksmithException.class, stream::toList);
        assertEquals(3, pages.get());
    }

    @Test
    void binaryAnswersComeBackAsBytes() {
        respond = request -> ok("\u0030\u00ff");
        assertArrayEquals(
                new byte[] {0x30, (byte) 0xff},
                management().build().getCertificateRevocationList("ca_a"));
        assertEquals("application/pkix-crl", seen.get(0).accept);
    }

    @Test
    void anUnknownEnumValueIsKept() throws IOException {
        var role = Json.MAPPER.readValue("\"auditor\"", ProjectRole.class);
        assertEquals(new ProjectRole("auditor"), role);
        assertEquals("\"auditor\"", Json.MAPPER.writeValueAsString(role));
    }

    @Test
    void badSettingsAreRefusedAtOnce() {
        assertRefused(() -> builder().enrollmentSecret(""));
        assertRefused(() -> builder().workloadIdentity("", "oidc"));
        assertRefused(() -> builder().workloadIdentity("lsw_a", ""));
        assertRefused(() -> builder().agentToken(""));
        assertRefused(() -> builder().timeout(Duration.ZERO));
        assertRefused(() -> builder().gatewayUrl(url).build());
        assertRefused(() -> builder().agentToken("tok").build());
        assertRefused(() -> builder().agentToken("tok").gatewayUrl("/relative").build());
        assertRefused(() -> builder().agentToken("tok").gatewayUrl("ftp://x").build());
        assertRefused(() -> builder().gatewayUrl(url).enrollmentSecret("lse_a").build());
        var noKey = LocksmithManagement.builder().baseUrl(url);
        noKey.environment = Map.of("LOCKSMITH_API_KEY", "")::get;
        assertRefused(noKey::build);
        assertRefused(() -> management().token(""));
        var following = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
        assertRefused(() -> management().httpClient(following).build());
    }

    private static void assertRefused(org.junit.jupiter.api.function.Executable settings) {
        assertThrows(IllegalArgumentException.class, settings);
    }

    private static String trace(Throwable error) {
        var out = new StringWriter();
        error.printStackTrace(new PrintWriter(out));
        return out.toString();
    }
}
