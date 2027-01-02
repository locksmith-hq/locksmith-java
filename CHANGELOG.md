# Changelog

## Unreleased (0.1.0-beta.1)

First version, with the same contract as the other Locksmith SDKs:

- `LocksmithAgent`: enrollment secret, workload identity or a given token; grants, relay, AWS credentials, KMS and MCP.
- `LocksmithManagement`: the whole management API (324 operations).
- `LocksmithAgent.gcpCredentials`: a short-lived Google Cloud access token for a bound service account.
- `approvalStatus`, `LocksmithException.approvalId()` and `approvalUrl()`: wait for a person to approve a call the gateway held, then make it
  again.
- `LocksmithException.detail()` and the error's text say why the gateway refused a call, when it explains it.
- `LocksmithManagement` signs in with an API key: pass it to `token()`, or leave that out and set `LOCKSMITH_API_KEY`.
