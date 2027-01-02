# Locksmith SDK for Java

The Java and Kotlin client for [Locksmith](https://github.com/locksmith-hq/locksmith), for Java 17 and later:

- `LocksmithAgent`: what an agent calls. It exchanges an enrollment secret or a workload's OIDC token for a short-lived
  agent token, keeps it fresh, lists grants, relays HTTP calls through the gateway, gets AWS and Google
  Cloud credentials and uses KMS keys. It never holds a stored secret.
- `LocksmithManagement`: the management API, generated from `spec/control-plane.json`. A person or an admin tool calls
  it with an API key or the person's access token.

Version 0.1.0-beta.1, Apache-2.0. Not published to Maven Central yet. It needs Jackson and nothing else at run time;
nullness is annotated with JSpecify, so Kotlin sees which values may be null.

## Install (from source)

```sh
git clone https://github.com/locksmith-hq/locksmith-java
cd locksmith-java && mvn install -DskipTests
```

```xml
<dependency>
  <groupId>com.withlocksmith</groupId>
  <artifactId>locksmith-sdk</artifactId>
  <version>0.1.0-beta.1</version>
</dependency>
```

## Agent client

```java
import com.withlocksmith.sdk.*;

LocksmithAgent agent = LocksmithAgent.builder()
        .gatewayUrl("https://gateway.locksmith.example.com")
        .controlPlaneUrl("https://locksmith.example.com")
        .enrollmentSecret(secret)
        .build();

Grant grant = agent.listGrants().grants().get(0);
RelayResponse response = agent.relay(
        RelayRequest.builder(grant.secretId(), grant.currentVersion(), "POST", "https://api.example.com/v1/items")
                .header("content-type", "application/json")
                .body("{\"name\":\"x\"}")
                .build());
response.status();   // the upstream's status: data, not an exception
response.text();     // or response.body() for the bytes

AwsCredentials aws = agent.awsCredentials(AwsCredentialsRequest.forRole("arn:aws:iam::123456789012:role/deploy"));
GcpCredentials gcp = agent.gcpCredentials(GcpCredentialsRequest.forSecret(grant.secretId()));
gcp.accessToken().reveal();
```

Ways to sign in:

| Builder method | Credential |
|---|---|
| `enrollmentSecret(secret)` | an enrollment secret |
| `workloadIdentity("lsw_ci_deploy", oidcToken)` | an OIDC token (CI, Kubernetes), or a `Supplier` that reads a fresh one |
| `agentToken(token)` | an agent token from elsewhere, or a `Supplier`; needs no control plane |

What you leave out comes from `LOCKSMITH_GATEWAY_URL`, `LOCKSMITH_CONTROL_PLANE_URL` and
`LOCKSMITH_ENROLLMENT_SECRET`; `LocksmithAgent.fromEnvironment()` takes all three from there.

A token is exchanged before a call when there is none or it has less than 60 seconds left, and concurrent callers
share one exchange. If the gateway answers 401, that call fails and the next one exchanges again. `authenticate()`
does the exchange up front, to check the credential at start.

Calls block, so they work well on virtual threads. Interrupting the thread stops the call. An agent is thread-safe;
share one.

### Approvals

When a person must approve a call first, it fails with `error()` `approval_required`, and the exception's `approvalId()`
and `approvalUrl()` say which approval and where to give it. `agent.approvalStatus(id, Duration.ofSeconds(50))` waits up
to 50 seconds for the decision. Once it is `ApprovalStatus.APPROVED`, make the same call again.

### KMS

```java
byte[] context = "order=42".getBytes(UTF_8);   // optional; not secret; needed again to decrypt
KmsCiphertext encrypted = agent.kms().encrypt("kms_orders", plaintext, context);
KmsPlaintext decrypted = agent.kms().decrypt("kms_orders", encrypted.ciphertext(), context);

KmsSignature signature = agent.kms().sign("kms_orders", message);
boolean valid = agent.kms().verify("kms_orders", message, signature.signature());
```

Also `reEncrypt`, `generateDataKey`, `generateMac` and `verifyMac`. Everything is `byte[]`; the SDK does the base64.

### MCP

`agent.mcpUrl()` is the gateway's MCP endpoint. If your MCP client has a hook for each request, call
`agent.authorize(requestBuilder, url)` in it to add a fresh agent token. If you send requests yourself, use
`agent.send(request, bodyHandler)`, which also drops the token when the gateway answers 401. Both refuse any other
origin.

## Management client

```java
import com.withlocksmith.sdk.model.*;

LocksmithManagement client = LocksmithManagement.builder()
        .baseUrl("https://locksmith.example.com")
        .token(apiKey)          // or a person's token, or a Supplier; left out: LOCKSMITH_API_KEY
        .orgId("org_team")      // optional: the workspace; an API key belongs to one and needs none
        .build();

Agent agent = client.getAgent("agt_a");

// Every item of every page, fetched as it is read:
Paging.stream(cursor -> client.listAgents(ListAgentsQuery.builder().cursor(cursor).build()))
        .forEach(a -> System.out.println(a.name()));
```

There is one method per operation. Models are records; the ones you send have a `builder()`. Enums keep a value they
do not know, so an answer from a newer server still parses.

## Errors, timeouts and redirects

A failure is a `LocksmithException` (unchecked): from the gateway with `status()`, `error()` (such as `no_grant`),
`reason()`, `requestId()` and, when the gateway explains it, `detail()`; from the control plane with `status()`, `title()` and `detail()`. When there was no
answer `status()` is 0, `isTimeout()` says whether time ran out (`timeout(...)` on the builder, 30 seconds by default)
and `getCause()` has the cause. Nothing is retried.

Redirects are never followed, because that could send a credential to another address: a 3xx is an error. For a proxy
or a private root certificate, pass your own `java.net.http.HttpClient`; one that follows redirects is refused.

## Secrets

Credentials, AWS secret keys, Google Cloud tokens and KMS plaintexts appear in no exception message and no `toString()`. Values the SDK
hands back as `SecretString` print and serialize as `[REDACTED]`; `reveal()` gives the value. Management models that
carry a credential, such as `AgentToken`, leave it out of `toString()`, but writing one as JSON includes it, because
that is how it is sent. The SDK logs nothing.

## Develop

Needs a JDK (17 or later; 21 for the formatter), Maven and `python3`, which runs the generator and the mock server.

```sh
mvn verify                          # tests, 85% coverage of the code that is not generated, jar, sources, javadoc
mvn spotless:apply                  # format
python3 tools/generate.py           # after a spec sync: rewrite the generated code
python3 tools/generate.py --check   # what CI runs: fail if it is stale
```

The generated code is `ManagementOperations.java` and the `model` package. The generator supports exactly the OpenAPI
constructs the spec uses and stops with an error on anything new.

The API descriptions in `spec/` come from the `locksmith` repository. `python3 spec/sync.py --ref <commit>` updates them
to one of its commits, then generate again; CI fails when they differ from the commit in `spec/SOURCE`. The
scenarios in `fixtures/` are this repository's own copy of the ones every Locksmith SDK runs, so make a change to them
in the other SDKs too. CI also fails on a file over 1,000 lines that is not generated (`scripts/check-file-length.sh`).
