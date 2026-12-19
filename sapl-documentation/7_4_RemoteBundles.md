---
layout: default
title: Remote Bundles
parent: SAPL Node
nav_order: 704
---

## Remote Bundle Configuration

SAPL PDP nodes can fetch `.saplbundle` files from a remote HTTP server. This enables
centralized policy distribution without requiring filesystem access on the node.

### Deployment Models

- **Open core:** Any HTTP server (S3, CDN, Nginx, Artifactory) serves bundles as
  static files.
- **Enterprise:** A Policy Administration Point (PAP) manages bundles for a node
  cluster using the same HTTP protocol.

### Enabling Remote Bundles

Set the PDP configuration type to `REMOTE_BUNDLES`:

```yaml
io.sapl.pdp.embedded:
  pdpConfigType: REMOTE_BUNDLES

  remoteBundles:
    baseUrl: https://pap.example.com/bundles
    pdpIds:
      - production
      - staging
```

Bundles are addressed by convention: `{baseUrl}/{pdpId}`. The example above resolves to:
- `GET https://pap.example.com/bundles/production`
- `GET https://pap.example.com/bundles/staging`

### Configuration Reference

All properties live under `io.sapl.pdp.embedded.remoteBundles`:

| Property               | Type                     | Default      | Description                              |
|------------------------|--------------------------|--------------|------------------------------------------|
| `baseUrl`             | `String`                 | _(required)_ | Base URL of the bundle server.           |
| `pdpIds`              | `List<String>`           | _(required)_ | PDP identifiers to fetch bundles for.    |
| `mode`                 | `POLLING` or `LONG_POLL` | `POLLING`    | Change detection mode.                   |
| `pollInterval`        | `Duration`               | `PT5S`       | Interval between polls (POLLING mode).   |
| `longPollTimeout`    | `Duration`               | `PT30S`      | Server hold time (LONG_POLL mode).       |
| `authHeaderName`     | `String`                 | _(none)_     | HTTP header name for authentication.     |
| `authHeaderValue`    | `String`                 | _(none)_     | HTTP header value for authentication.    |
| `allowInsecureTransport` | `boolean`             | `false`      | Permit auth credentials over plaintext HTTP. |
| `followRedirects`     | `boolean`                | `true`       | Follow HTTP 3xx redirects.               |
| `pdpIdPollIntervals`| `Map<String, Duration>`  | _(empty)_    | Per-pdpId poll interval overrides.       |
| `firstBackoff`        | `Duration`               | `PT0.5S`     | Initial backoff after a fetch failure.   |
| `maxBackoff`          | `Duration`               | `PT5S`       | Maximum backoff after repeated failures. |
| `staleAfterNoContact`     | `Duration`         | _(derived)_  | No-contact duration after which a pdpId is marked stale. |
| `failClosedAfterNoContact` | `Duration`       | _(off)_      | No-contact duration after which a pdpId fails closed.    |

### Change Detection

For each bundle and realm index, the node sends `If-None-Match` only when it has a
stored ETag. A `304 Not Modified` retains that ETag. A 304 on an unconditional
request counts as a fetch failure. A successful replacement without an ETag makes
the next request unconditional.

#### Regular Polling (works with any HTTP server)

The node sends `GET {baseUrl}/{pdpId}` at the configured interval. HTTP conditional
requests (`If-None-Match` with ETag) avoid redundant downloads. The server responds
`304 Not Modified` if the bundle has not changed.

```yaml
io.sapl.pdp.embedded:
  remoteBundles:
    mode: POLLING
    pollInterval: PT5S
```

#### Long-Poll (requires server support)

The node sends `GET {baseUrl}/{pdpId}` with `If-None-Match`. The server holds the
connection until the bundle changes or a timeout occurs. On change, the server responds
`200 OK` with the new bundle. On timeout, the server responds `304 Not Modified` and the
node reconnects immediately.

```yaml
io.sapl.pdp.embedded:
  remoteBundles:
    mode: LONG_POLL
    longPollTimeout: PT30S
```

If the server does not support long-polling (responds immediately with 304), the
behavior degrades gracefully to regular polling.

### Authentication

The node sends a configurable HTTP header on every request:

```yaml
io.sapl.pdp.embedded:
  remoteBundles:
    authHeaderName: Authorization
    authHeaderValue: Bearer eyJhbGciOiJSUz...
```

This covers OAuth2 bearer tokens, static API keys, and custom authentication headers.
Both `authHeaderName` and `authHeaderValue` must be provided together or both omitted.
When an authentication header is configured, the bundle URL must use `https` by default.
For trusted local or TLS-terminating deployments that intentionally use plaintext HTTP,
set `allowInsecureTransport: true`. The node logs a warning because the credential is sent
in cleartext on that hop.

### Bundle Security

Remote bundles use the same signature verification as local bundles via the shared
`bundleSecurity` configuration block. Signatures are mandatory by default for remote
bundles.

```yaml
io.sapl.pdp.embedded:
  pdpConfigType: REMOTE_BUNDLES

  bundleSecurity:
    publicKeyPath: /path/to/key.pub
    # OR
    publicKey: MCowBQYDK2VwAyEA...

    # Per-tenant key bindings (optional)
    keys:
      prod-key: MCowBQYDK2VwAyEA...
    tenants:
      production: [prod-key]
```

For individual tenants that should accept unsigned bundles without enabling the global escape hatch, use the `unsignedTenants` list:

```yaml
  bundleSecurity:
    publicKeyPath: /path/to/key.pub
    unsignedTenants:
      - development
      - staging
```

Tenants listed here may load unsigned bundles while all other tenants still require valid signatures.

For development only, disable signature verification globally:

```yaml
  bundleSecurity:
    allowUnsigned: true
```

### Per-pdpId Poll Interval

Each pdpId inherits the global `pollInterval` unless overridden:

```yaml
io.sapl.pdp.embedded:
  remoteBundles:
    pollInterval: PT60S
    pdpIdPollIntervals:
      staging: PT10S  # Override for staging
```

In this example, `production` polls every 60 seconds while `staging` polls every 10
seconds.

### Health and Lifecycle

The node exposes three health states via Spring Boot Actuator:

| State | Condition | Health Status |
|-------|-----------|---------------|
| DOWN | No bundle fetched yet (startup) | DOWN |
| UP | Bundle loaded, remote reachable | UP |
| DEGRADED | Bundle loaded, remote unreachable | UP (with warning) |

At startup, the node is DOWN. It transitions to UP per-pdpId as each bundle is
successfully fetched. If the remote becomes unreachable after a successful fetch, the
node continues serving the last-known bundle in DEGRADED state.

### Size Limit

Remote bundle responses are limited to 256 MiB. Bundles exceeding this limit are rejected. This limit is enforced by the client and cannot be configured.

### Retry Behavior

On fetch failure, the node retries with exponential backoff (with jitter). The backoff
starts at `firstBackoff` and caps at `maxBackoff`. After recovery, the backoff resets
to the initial value.

### Transport Freshness

Retries never stop, but a bundle server that stays unreachable means a pdpId keeps
serving an ever more out-of-date configuration without any signal. The node tracks the
wall-clock time since the last successful contact per pdpId, where a successful contact
is a `200` or a `304`. Failures, timeouts, and `4xx` or `5xx` responses do not reset it.

When that time exceeds `staleAfterNoContact`, the pdpId is marked `STALE` and reported
in the health endpoint while its last-good configuration keeps serving decisions. When it
is left unset, a threshold of `max(5 x effective poll cadence, PT60S)` is derived from the
poll or long-poll cadence. The next successful contact clears the stale mark automatically.

`failClosedAfterNoContact` is off by default. When set, it must be greater than
`staleAfterNoContact`. Once the no-contact time exceeds it, the pdpId drops its
last-good configuration and transitions to `ERROR`, so decisions fail closed and deny
while the pdpId stays visible in the health endpoint. The next successful contact loads a
fresh configuration and restores service. This trades availability for a hard freshness
bound and should only be enabled where a stale policy is worse than no policy.

### Graceful Shutdown

On application shutdown, all fetch loops are cancelled and HTTP connections are released.
No manual intervention is needed.

### Programmatic Configuration

For non-Spring environments, the builder API supports remote bundles directly:

```java
var securityPolicy = BundleSecurityPolicy.builder(publicKey).build();

var config = new RemoteBundleSourceConfig(
    "https://pap.example.com/bundles",
    List.of("production"),
    RemoteBundleSourceConfig.FetchMode.POLLING,
    Duration.ofSeconds(30),
    Duration.ofSeconds(30),
    "Authorization", "Bearer token",
    false, true, securityPolicy,
    Map.of(),
    Duration.ofMillis(500),
    Duration.ofSeconds(5));

var pdp = PolicyDecisionPointBuilder.withDefaults(mapper, clock)
    .withRemoteBundleSource(config)
    .withSecretsDecryptionKeyring(Keyring.of(currentRecipient, previousRecipient))
    .build()
    .pdp();
```

Keep current and previous recipient keys in the keyring while the remote publisher
reseals bundles. Restart the consumer after changing the keyring. Invalid updates,
including an unknown or mixed recipient, become configuration errors and do not
replace the last-good configuration.
