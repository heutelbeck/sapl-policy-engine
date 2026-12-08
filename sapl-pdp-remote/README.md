## Remote SAPL Policy Decision Point (PDP)

This module implements the PDP API in the form of a client library for a dedicated SAPL Server. This implements only the PDP itself, without any support for writing Policy Enforcement Points (PEPs). PEPs are implemented in their respective framework integration modules for the specific framework (e.g., Spring Boot, Axon, Vaadin).

### Configuration

The client is created via `RemotePolicyDecisionPoint.builder().http()` and supports the following settings after construction:

| Setting | Default | Description |
|---------|---------|-------------|
| `timeoutMillis` | 5000 | Request-response timeout for `decideOnce()`. Also used as the connect timeout for streaming connections (time to first decision). |
| `firstBackoffMillis` | 500 | Initial delay for exponential backoff on streaming reconnection. |
| `maxBackOffMillis` | 60000 | Maximum delay cap for exponential backoff. A sustained outage settles into a ~1 minute reconnect heartbeat rather than a tight retry loop. |
| `maxRetries` | unlimited | Maximum number of streaming reconnection attempts before giving up. |

Streaming connections use exponential backoff with jitter. Log severity escalates from WARN to ERROR after 5 consecutive failures. All communication failures result in `INDETERMINATE` (fail-closed).

### Authentication

The builder supports three mutually exclusive authentication methods:

- `basicAuth(key, secret)` - HTTP Basic Authentication
- `apiKey(key)` - Bearer token (`Authorization: Bearer <key>`)
- `oauth2(repository, registrationId)` - OAuth2 Client Credentials

### SSL/TLS

An `https://` base URL uses TLS automatically (Reactor Netty applies a default SSL context for the secure scheme). The builder default is `https://localhost:8443`; the SAPL Node ships plain HTTP on `http://localhost:8080`, so most consumers set `baseUrl` explicitly. To customize certificate trust:

- `secure(sslContext)` - Use a custom `SslContext`
- `withUnsecureSSL()` - Disable certificate verification (development only, logs a warning)
- `allowInsecureTransport()` - Permit a plaintext (non-https) connection to the PDP (development only, logs a warning)

A plaintext `http://` connection is refused at `build()` time with an `InsecureTransportException`, an `IllegalStateException`, with or without credentials. Without TLS, subscriptions, decisions and credentials can be read and decisions forged on the network. Set `allowInsecureTransport()` to accept that risk for local development, or use an `https://` base URL in production. The RSocket builder refuses a connection without `secure()` in the same way. A Unix domain socket (`socketPath(...)`) never leaves the host and needs neither TLS nor the opt-in.

### Secrets of Subscriptions

The client never looks into the secrets of a subscription. It takes everything in them as clear text.

- `sealSecretsWith(publicKey)` - Seal the secrets of each subscription to the X25519 public key of the PDP before they are sent, so only the PDP can read them
- `allowUnsealedSubscriptionSecrets()` - Send the secrets as given when no key is set (logs a warning when the client is built)

Without a key and without the opt-in, a request whose subscription holds secrets fails with an `UnsealedSubscriptionSecretsException`, an `IllegalStateException`, before anything is sent. This holds for `decide`, `decideOnce` and every multi-subscription request, also when only one subscription of a multi-subscription holds secrets. A subscription without secrets is always sent.

With a key every secret is sealed, also a text that already is an `ENC[...]` token, so hand the client clear text. If both the key and the opt-in are set, the key wins and the secrets are sealed.

With `allowUnsealedSubscriptionSecrets()` and TLS the secrets are protected on the way, but every party that ends TLS before the PDP, such as a proxy or a load balancer, and every log on that way can read them. Without TLS everyone on the network path can read them. SAPL Node refuses secrets in clear text unless its operator sets `io.sapl.node.allow-unsealed-subscription-secrets`.
