package com.withlocksmith.sdk;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.withlocksmith.sdk.Fixtures.MockServer;
import com.withlocksmith.sdk.model.ListAgentsQuery;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Runs every shared scenario against the mock server, with the canary values as inputs, and looks
 * for them in every text the SDK produced.
 */
class ScenarioTest {
    private static final String SECRET_ID = "0190d8a4-0000-7000-8000-000000000001";

    /** Someone else's mapper, as in a log encoder. */
    private static final ObjectMapper ANY_MAPPER =
            JsonMapper.builder()
                    .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
                    .addModule(
                            new com.fasterxml.jackson.databind.module.SimpleModule()
                                    .addSerializer(
                                            Instant.class,
                                            new com.fasterxml.jackson.databind.ser.std
                                                    .ToStringSerializer()))
                    .build();

    private final List<String> texts = new ArrayList<>();
    private Map<String, String> canary;
    private String url;

    static List<String> scenarios() throws IOException {
        return Fixtures.scenarios();
    }

    @ParameterizedTest
    @MethodSource("scenarios")
    void passesWithoutLeaks(String scenario) throws Exception {
        canary = Fixtures.canary();
        try (var server = new MockServer(scenario)) {
            url = server.url;
            run(scenario);
            assertEquals("", server.problems());
        }
        assertFalse(texts.isEmpty());
        canary.forEach((name, value) ->
                assertTrue(
                        texts.stream().noneMatch(text -> text.contains(value)),
                        () -> name + " leaked"));
    }

    private void run(String scenario) throws Exception {
        switch (scenario) {
            case "agent-relay" -> agentRelay();
            case "agent-token-refresh" -> agentTokenRefresh();
            case "approval-required" -> approvalRequired();
            case "aws-credentials" -> awsCredentials();
            case "bad-request-reason" -> badRequestReason();
            case "enrollment-refused" -> enrollmentRefused();
            case "gateway-unauthenticated" -> gatewayUnauthenticated();
            case "gcp-credentials" -> gcpCredentials();
            case "kms-encrypt" -> kmsEncrypt();
            case "kms-sign" -> kmsSign();
            case "management-org-header" -> managementOrgHeader();
            case "management-paging" -> managementPaging();
            case "management-problem" -> managementProblem();
            case "mcp-upstreams" -> mcpUpstreams();
            case "redirect-refused" -> redirectRefused();
            case "relay-binary" -> relayBinary();
            case "relay-refused" -> relayRefused();
            case "token-rejected" -> tokenRejected();
            case "workload-token" -> workloadToken();
            default -> throw new IllegalStateException("No test for scenario " + scenario);
        }
    }

    private <T> T seen(T value) throws IOException {
        texts.add(String.valueOf(value));
        texts.add(ANY_MAPPER.writeValueAsString(value));
        return value;
    }

    private LocksmithException fails(Executable call) {
        var error = assertThrows(LocksmithException.class, call);
        var trace = new StringWriter();
        error.printStackTrace(new PrintWriter(trace));
        texts.add(trace.toString());
        return error;
    }

    private LocksmithAgent.Builder builder() {
        return LocksmithAgent.builder().gatewayUrl(url).controlPlaneUrl(url);
    }

    private LocksmithAgent agent() throws IOException {
        return seen(builder().enrollmentSecret(canary.get("enrollment_secret")).build());
    }

    private LocksmithManagement.Builder management() {
        return LocksmithManagement.builder().baseUrl(url).token(canary.get("person_token"));
    }

    private void agentRelay() throws IOException {
        var agent = agent();
        var grants = seen(agent.listGrants());
        assertEquals("0190d8a4-0000-7000-8000-0000000000a1", grants.agentId());
        var grant = grants.grants().get(0);
        assertEquals(SECRET_ID, grant.secretId());
        assertEquals("sec_openai", grant.publicId());
        assertEquals("OPENAI_API_KEY", grant.secretName());
        assertEquals("relay", grant.mode());
        assertNull(grant.expiresAt());
        assertEquals("https://api.openai.com", grant.allowedOrigin());
        assertEquals(3, grant.currentVersion());

        var request =
                RelayRequest.builder(
                                grant.secretId(),
                                grant.currentVersion(),
                                "POST",
                                "https://api.openai.com/v1/chat/completions")
                        .header("content-type", "application/json")
                        .body("{\"model\":\"x\"}")
                        .build();
        var response = seen(agent.relay(seen(request)));
        assertTrue(response.isSuccess());
        assertEquals("application/json", response.header("Content-Type").orElseThrow());
        assertEquals("{\"id\":\"chatcmpl-1\",\"key\":\"[REDACTED]\"}", response.text());
    }

    private void agentTokenRefresh() throws IOException {
        var agent = agent();
        // The first token arrives with too little life left: it serves this call ...
        seen(agent.listGrants());
        // ... and the next one exchanges again first.
        assertTrue(seen(agent.listGrants()).grants().isEmpty());
        seen(agent);
    }

    private void approvalRequired() throws IOException {
        var agent = agent();
        var request =
                RelayRequest.builder(SECRET_ID, 3, "GET", "https://api.openai.com/v1/models")
                        .build();
        var error = fails(() -> agent.relay(request));
        assertEquals("approval_required", error.error());
        assertEquals("A person must approve this call first.", error.detail());
        assertEquals("https://locksmith.example.com/approvals/apv_orders", error.approvalUrl());
        // Asks for the most the gateway allows, 50 seconds.
        assertEquals(
                ApprovalStatus.APPROVED,
                agent.approvalStatus(error.approvalId(), Duration.ofMinutes(1)));
        assertEquals("{\"data\":[]}", agent.relay(request).text());
    }

    private void gcpCredentials() throws IOException {
        var request =
                GcpCredentialsRequest.forSecret(SECRET_ID).withDuration(Duration.ofMinutes(15));
        var credentials = seen(agent().gcpCredentials(seen(request)));
        assertEquals(canary.get("gcp_token"), seen(credentials.accessToken()).reveal());
        assertEquals(
                "deploy@example-project.iam.gserviceaccount.com", credentials.serviceAccount());
        assertEquals(Instant.parse("2099-01-01T00:15:00Z"), credentials.expiresAt());
    }

    private void awsCredentials() throws IOException {
        var request =
                AwsCredentialsRequest.forRole("arn:aws:iam::000000000000:role/deploy")
                        .withDuration(Duration.ofMinutes(15));
        var credentials = seen(agent().awsCredentials(seen(request)));
        assertEquals("ASIAEXAMPLE", credentials.accessKeyId());
        assertEquals(Instant.parse("2099-01-01T00:15:00Z"), credentials.expiration());
        assertEquals(canary.get("aws_secret"), seen(credentials.secretAccessKey()).reveal());
        assertEquals(canary.get("aws_session"), credentials.sessionToken().reveal());

        var document = Json.MAPPER.readTree(credentials.toCredentialProcessJson());
        assertEquals(1, document.path("Version").asInt());
        assertEquals(canary.get("aws_secret"), document.path("SecretAccessKey").asText());
        assertEquals("2099-01-01T00:15:00Z", document.path("Expiration").asText());
    }

    private void badRequestReason() throws IOException {
        var agent = agent();
        var error = fails(() -> agent.awsCredentials(AwsCredentialsRequest.forRole("not-an-arn")));
        assertEquals(400, error.status());
        assertEquals("bad_request", error.error());
        assertEquals("role_arn", error.reason());
        assertEquals("req-400", error.requestId());
    }

    private void enrollmentRefused() throws IOException {
        var error = fails(agent()::listGrants);
        assertEquals(401, error.status());
        assertEquals("Unauthorized", error.title());
        assertEquals("invalid enrollment secret", error.detail());
    }

    private void gatewayUnauthenticated() throws IOException {
        var error = fails(agent()::listGrants);
        assertEquals(401, error.status());
        assertEquals("unauthenticated", error.error());
        assertEquals("req-401", error.requestId());
    }

    private void kmsEncrypt() throws IOException {
        String key = "kms_orders";
        var kms = agent().kms();
        byte[] plaintext = canary.get("kms_plaintext").getBytes(UTF_8);
        byte[] context = "order=42".getBytes(UTF_8);

        var encrypted = seen(kms.encrypt(key, plaintext, context));
        assertEquals(1, encrypted.keyVersion());
        assertArrayEquals(
                plaintext, seen(kms.decrypt(key, encrypted.ciphertext(), context)).plaintext());

        var again =
                seen(
                        kms.reEncrypt(
                                key, encrypted.ciphertext(), context, "order=43".getBytes(UTF_8)));
        assertEquals(2, again.keyVersion());
        assertEquals(1, again.sourceKeyVersion());

        var dataKey = seen(kms.generateDataKey(key));
        assertEquals(canary.get("kms_data_key"), new String(dataKey.plaintext(), UTF_8));
        assertTrue(dataKey.ciphertext().length > 0);
    }

    private void kmsSign() throws IOException {
        String key = "kms_orders";
        var kms = agent().kms();
        byte[] message = "release-1.2.3".getBytes(UTF_8);
        assertTrue(kms.verify(key, message, seen(kms.sign(key, message)).signature()));
        assertFalse(kms.verifyMac(key, message, seen(kms.generateMac(key, message)).mac()));
    }

    private void managementOrgHeader() throws IOException {
        var token = canary.get("person_token");
        var client = seen(management().token(() -> token).orgId("org_team").build());
        var agent = seen(client.getAgent("agt_a"));
        assertEquals("agt_a", agent.id());
        assertEquals("a", agent.name());
        assertEquals(Instant.parse("2026-12-01T00:00:00Z"), agent.createdAt());
    }

    private void managementPaging() throws IOException {
        var client = seen(management().build());
        var ids =
                Paging.stream(cursor ->
                                client.listAgents(
                                        ListAgentsQuery.builder().limit(2).cursor(cursor).build()))
                        .map(agent -> agent.id())
                        .toList();
        assertEquals(List.of("agt_a", "agt_b", "agt_c"), ids);
    }

    private void managementProblem() {
        var client = management().build();
        var error = fails(() -> client.getAgent("agt_missing"));
        assertEquals(404, error.status());
        assertEquals("Not Found", error.title());
        assertEquals("no such agent", error.detail());
    }

    private void mcpUpstreams() throws IOException {
        var agent = agent();
        assertEquals(List.of("github", "linear"), agent.listMcpUpstreams());
        assertEquals(url + "/mcp", agent.mcpUrl().toString());
    }

    private void redirectRefused() throws IOException {
        assertEquals(307, fails(agent()::listGrants).status());
    }

    private void relayBinary() throws IOException {
        var request =
                RelayRequest.builder(
                                SECRET_ID,
                                3,
                                "GET",
                                "https://api.openai.com/v1/files/file-1/content")
                        .build();
        var response = seen(agent().relay(request));
        assertEquals(404, response.status());
        assertFalse(response.isSuccess());
        assertArrayEquals(new byte[] {0, 1, 2, (byte) 0xff}, response.body());
    }

    private void relayRefused() throws IOException {
        var agent = agent();
        var request =
                RelayRequest.builder(SECRET_ID, 3, "GET", "https://api.openai.com/v1/models")
                        .build();
        var error = fails(() -> agent.relay(request));
        assertEquals(403, error.status());
        assertEquals("no_grant", error.error());
        assertEquals("req-403", error.requestId());
    }

    private void tokenRejected() throws IOException {
        var agent = agent();
        assertEquals(401, fails(agent::listGrants).status());
        assertTrue(seen(agent.listGrants()).grants().isEmpty());
    }

    private void workloadToken() throws IOException {
        var agent =
                seen(builder().workloadIdentity("lsw_ci_deploy", canary.get("oidc_token")).build());
        assertEquals(SECRET_ID, seen(agent.listGrants()).grants().get(0).secretId());
    }
}
