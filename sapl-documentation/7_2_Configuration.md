---
layout: default
title: Configuration
parent: SAPL Node
nav_order: 702
---

## SAPL Node Configuration

SAPL Node is configured via Spring Boot's `application.yml`. This page is the reference for all runtime settings that control PDP behavior, authentication, and diagnostics.

For policy level configuration such as the combining algorithm, variables, and secrets, see [PDP Configuration](../2_2_PDPConfiguration/). For bundle security and remote bundle properties, see [Remote Bundles](../7_4_RemoteBundles/).

### Configuration File Location

SAPL Node ships with a self-documenting `application.yml` built into the JAR. The defaults are functional out of the box: no TLS, no authentication required, policies loaded from the current directory.

To override defaults, place an `application.yml` in a `config/` directory next to the JAR. Spring Boot loads this file automatically on startup, and its values take precedence over the built-in defaults.

To use a different location, pass the path as a startup argument:

```shell
sapl --spring.config.location=file:/etc/sapl/application.yml
```

In containerized deployments, every property can be set via environment variables. Spring Boot converts property names to uppercase with underscores replacing dots and hyphens. For example, `io.sapl.pdp.embedded.pdp-config-type` becomes `IO_SAPL_PDP_EMBEDDED_PDP_CONFIG_TYPE`. The properties of the attribute repository instances are the exception, see [Attribute Repositories](#attribute-repositories).

Configuration values follow Spring Boot's standard precedence: command line arguments override environment variables, and environment variables override values in `application.yml`.

### PDP Properties

All properties live under the prefix `io.sapl.pdp.embedded`:

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `enabled` | `boolean` | `true` | Enables the embedded PDP auto configuration. |
| `pdp-config-type` | `PDPDataSource` | `RESOURCES` | Policy source type. One of `RESOURCES`, `DIRECTORY`, `MULTI_DIRECTORY`, `BUNDLES`, or `REMOTE_BUNDLES`. SAPL Node overrides this to `DIRECTORY` (binary) or `BUNDLES` (packages, Docker). See [Policy Sources](../7_3_PolicySources/). |
| `config-path` | `String` | `.` | Path to `pdp.json`. For `RESOURCES`, this is relative to the classpath root. For filesystem sources, it is an absolute or relative filesystem path. The SAPL Node default is `.` (current directory). Package installations override this to `/var/lib/sapl`. |
| `policies-path` | `String` | `.` | Path to `.sapl` files or bundles. Same path resolution rules as `config-path`. The SAPL Node default is `.` (current directory). |
| `function-cache-size` | `int` | `10000` | Maximum number of entries in the function result cache. SAPL functions are pure and side-effect-free, so results are cached across evaluations using Window-TinyLFU eviction. Set to `0` to disable caching. |
| `attribute-repository.capacity` | `int` | `1024` | Maximum number of published transactions that may wait in the attribute repository to be applied. A transaction published while this many wait is rejected. Must be at least `1`. In SAPL Node it applies to each attribute repository instance. |
| `coarse-timestamps` | `boolean` | `false` | Uses a coarse-resolution cached clock for observability timestamps (decision trace and attribute value freshness) instead of the accurate system clock. Cheaper per decision at high throughput, at the cost of coarser timestamp precision. Temporal policy reasoning (time PIP, certificate validity, JWT expiry, scheduling) always uses the accurate clock. |
| `metrics-enabled` | `boolean` | `false` (code) / `true` (shipped) | Records PDP decision metrics for Prometheus via Micrometer. The engine default is `false`; the node's bundled `application.yml` enables it. See [Monitoring](../7_7_Monitoring/). |
| `print-trace` | `boolean` | `false` | Logs the full JSON evaluation trace on each decision. |
| `print-json-report` | `boolean` | `false` | Logs the JSON evaluation report on each decision. |
| `print-text-report` | `boolean` | `false` | Logs a human readable text evaluation report on each decision. |
| `pretty-print-reports` | `boolean` | `false` | Pretty prints JSON in logged traces and reports. |
| `print-subscription-events` | `boolean` | `false` | Logs new authorization subscription lifecycle events. |
| `print-unsubscription-events` | `boolean` | `false` | Logs ended authorization subscription lifecycle events. |

Bundle security sub properties (`bundle-security.*`) and remote bundle sub properties (`remote-bundles.*`) are documented in [Remote Bundles](../7_4_RemoteBundles/).

### Node Properties

All properties live under the prefix `io.sapl.node`:

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `allow-no-auth` | `boolean` | `false` | Permits unauthenticated requests. Disabled by default (fail-closed). Set to `true` for local exploration when no upstream authentication is in place. For each transport bound to an address other than loopback, the node then warns at start and names what clients without authentication may do there: request authorization decisions, change and read attribute values, or both. |
| `allow-basic-auth` | `boolean` | `false` | Enables HTTP Basic authentication. |
| `allow-api-key-auth` | `boolean` | `false` | Enables API key authentication via Bearer tokens. |
| `allow-oauth2-auth` | `boolean` | `false` | Enables OAuth2/JWT authentication. |
| `allow-unsealed-subscription-secrets` | `boolean` | `false` | Accepts the secrets of authorization subscriptions in clear text. By default the node accepts them only sealed for one of its keys (`io.sapl.pdp.embedded.secrets.private-key-paths`, see `sapl secrets seal`) and refuses others. When enabled, only TLS protects the secrets on the way to the node, and the node warns at start. Partly sealed secrets and secrets the node cannot unseal are refused either way. |
| `reject-on-missing-pdp-id` | `boolean` | `false` | Rejects users at startup if their `pdp-id` is not set. When `false`, missing values default to `default-pdp-id`. |
| `default-pdp-id` | `String` | `"default"` | Fallback PDP identifier for users without an explicit `pdp-id`. |
| `users[].id` | `String` | | Client identifier for logging and diagnostics. |
| `users[].pdp-id` | `String` | | PDP identifier that routes this client to a specific tenant's policies. |
| `users[].basic.username` | `String` | | Username for HTTP Basic authentication. |
| `users[].basic.secret` | `String` | | Argon2 encoded password for HTTP Basic authentication. |
| `users[].api-key-id` | `String` | | Public identifier of the API key (the middle segment of the `sapl_<id>_<secret>` wire format), generated by `sapl generate apikey` and printed alongside the encoded key. Required for every api-key user: the server refuses to start if an `api-key` is configured without its `api-key-id`. Used to route incoming API key requests to the matching user in O(1). |
| `users[].api-key` | `String` | | Argon2 encoded API key. The client sends the plaintext key as a Bearer token in the `Authorization` header. |
| `oauth.pdp-id-claim` | `String` | `"sapl_pdp_id"` | JWT claim carrying the PDP identifier for tenant routing. Accepts a top-level claim name or a dot-separated path into nested claims, for example `resource_access.sapl.tenant`. An exact top-level claim wins over path interpretation, so claim names containing literal dots keep working. A malformed value (blank, or empty path segments) refuses startup. |
| `oauth.audiences` | `List<String>` | `[]` (not checked) | Audience access gate. When non-empty, a token must carry at least one of the listed values in its `aud` claim or it is rejected. Without it, any valid token from the issuer grants PDP access, so set it whenever the IdP is shared with other services and mints per-service audiences. |
| `oauth.required-scopes` | `List<String>` | `[]` (not checked) | Scope access gate. When non-empty, a token must carry at least one of the listed scopes (space-delimited `scope` claim or `scp` array) or it is rejected. The complement to `audiences` for IdPs where per-service audiences are impractical, for example a Keycloak client scope such as `sapl:pdp`. Blank entries refuse startup. |
| `scalar.oauth-client-id` | `String` | | OIDC client id pre-filled in the Scalar API reference Authorize dialog. Optional and independent of whether OAuth2 is enabled server-side. |
| `scalar.oauth-redirect-uri` | `String` | `/scalar` | Redirect URI used by the Scalar API reference OAuth2 flow. |
| `keep-alive` | `long` | `15` | Seconds between SSE keep-alive frames on idle streaming connections. Prevents proxies and firewalls from dropping inactive connections and lets the server detect clients that drop without closing. Always on and cannot be disabled; values below `1` are raised to the default. Keep it below the smallest proxy idle timeout on the path. See [Reverse Proxy Configuration](../7_6_Security/#reverse-proxy-configuration). |
| `max-multi-subscription-count` | `int` | `256` | Maximum number of entries accepted in one `MultiAuthorizationSubscription` on public HTTP and RSocket PDP endpoints. Requests above the limit are rejected before PDP fan-out. Raise only for clients that intentionally batch more subscriptions in one request. |
| `http.sse.keep-alive-pool-size` | `int` | `0` (auto) | Size of the scheduled thread pool that emits SSE keep-alive frames. `0` (or any non-positive value) auto-sizes to `max(2, availableProcessors / 2)`. |
| `http.auth-cache.positive-ttl` | `Duration` | `5m` | Time successful authentication results stay cached on the bypass-Spring `/api/pdp/*` HTTP path before re-verification. Higher values trade staleness for fewer Argon2 verifications per second. |
| `http.auth-cache.negative-ttl` | `Duration` | `5s` | Time failed authentication results stay cached. Short by design so a transient lookup miss recovers quickly while still throttling brute-force probes. |
| `http.auth-cache.max-size` | `long` | `10000` | Maximum number of cached authentication outcomes. Caps memory exposure when a client cycles through many distinct `Authorization` headers. Caffeine evicts least-recently-used entries when the cap is reached. |

See [Security](../7_6_Security/) for details on each authentication mode and credential generation.

### RSocket Properties

All properties live under the prefix `io.sapl.node.rsocket`. The RSocket endpoint is enabled by default on port 7000.

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `enabled` | `boolean` | `true` | Enables the RSocket PDP endpoint, which speaks the SAPL binary format and protobuf. |
| `address` | `String` | `127.0.0.1` | Network interface the RSocket endpoint binds to. The default accepts connections from the same host only. Ignored when `socket-path` is set. |
| `port` | `int` | `7000` | TCP port for RSocket connections. Ignored when `socket-path` is set. |
| `socket-path` | `String` | | Unix domain socket path. When set, the server binds to this socket instead of TCP. Requires platform support (Linux epoll or macOS kqueue). |
| `max-inbound-payload-size` | `int` | `16777215` | Maximum size in bytes of an inbound RSocket payload. The RSocket protocol fixes the per-frame ceiling at 16 MB; the configured value must be at least that, since any single frame must fit. Per-IP and per-account caps belong at an upstream load balancer or firewall. |
| `ssl.bundle` | `String` | | Name of a Spring Boot SSL bundle (configured under `spring.ssl.bundle.*`) used to terminate TLS on the RSocket transport. When unset, the server speaks plain TCP. The same bundle definition can be shared with the HTTP server, so a single keystore covers both transports. |

Connection lifetime is soft. JWT credentials are validated at every decision call. Expired tokens are then rejected, and the client is expected to reconnect with a refreshed credential. The server does not maintain a separate hard-disconnect timer.

Without further configuration, connection counts are bounded only by the OS file-descriptor limit (`ulimit -n` on Linux). A global cap on concurrent connections and streams is available, see [Admission Limits and Rate Limiting](#admission-limits-and-rate-limiting). Per-IP or per-account caps are not enforced inside the node and need to be applied at an upstream load balancer or firewall.

Example:

```yaml
io.sapl.node:
  rsocket:
    enabled: true
    port: 7000
```

Unix domain socket (alternative to TCP):

```yaml
io.sapl.node:
  rsocket:
    enabled: true
    socket-path: /var/run/sapl.sock
```

TLS via a shared SSL bundle (same bundle as the HTTP server):

```yaml
spring:
  ssl:
    bundle:
      jks:
        sapl-bundle:
          key:
            alias: sapl-node
            password: changeit
          keystore:
            location: file:/etc/sapl/keystore.p12
            password: changeit
            type: PKCS12

server:
  ssl:
    enabled: true
    bundle: sapl-bundle

io.sapl.node:
  rsocket:
    enabled: true
    ssl:
      bundle: sapl-bundle
```

CLI clients connect with `--rsocket`, which uses TLS by default (and `--insecure` to skip certificate verification against self-signed dev certificates).

The RSocket endpoint shares the same authentication configuration as the HTTP endpoints (`io.sapl.node.users`, `allow-basic-auth`, `allow-api-key-auth`, `allow-oauth2-auth`). Authentication occurs once at connection setup. See [RSocket API](../6_1_HTTPApi/#rsocket-api) for the wire protocol specification.

### Admission Limits and Rate Limiting

All properties live under the prefix `io.sapl.node.limits`. Every limit is disabled by default. The default `0` means unbounded, which preserves the previous behavior and keeps the request path free of any admission code. A positive value enforces the corresponding check at connection or request admission, never on the hot path of established streams, so configured limits do not slow down decision delivery.

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `http.sse.max-concurrent-streams` | `int` | `0` (unbounded) | Global cap on concurrently open SSE decision streams across `/api/pdp/decide`, `/api/pdp/multi-decide`, and `/api/pdp/multi-decide-all`. Requests beyond the cap are rejected with `503 Service Unavailable` and a `Retry-After` header before authentication and body parsing. A slot is released when its stream ends, including client disconnects detected by keep-alive frames and closes at credential expiry. |
| `http.requests-per-second` | `int` | `0` (unbounded) | Global rate limit on the unary HTTP endpoints `/api/pdp/decide-once` and `/api/pdp/multi-decide-all-once`. Allows a burst of up to one second worth of requests, then throttles to the configured steady rate. Requests beyond the rate are rejected with `429 Too Many Requests` and a `Retry-After` header. |
| `rsocket.max-connections` | `int` | `0` (unbounded) | Global cap on concurrent RSocket connections. Connections beyond the cap are rejected at setup with the RSocket `REJECTED_SETUP` error, which clients treat as retriable. |
| `rsocket.max-streams-per-connection` | `int` | `0` (unbounded) | Cap on concurrent decision streams for each RSocket connection. Streams beyond the cap are rejected with the RSocket `REJECTED` error. |
| `rsocket.requests-per-second` | `int` | `0` (unbounded) | Global rate limit on unary RSocket requests (the `decide-once` and `multi-decide-all-once` routes). Requests beyond the rate are rejected with the RSocket `REJECTED` error. |

All rejections fail closed. A shed request never produces an authorization decision, so a client cannot mistake load shedding for a policy outcome. Every rejection increments the `sapl.limits.rejections` counter, tagged with the shedding surface, and emits a rate limited warning in the log. See [Monitoring](../7_7_Monitoring/#decision-metrics).

These limits compose with the existing per request bounds. `max-multi-subscription-count` limits the entries inside one multi subscription, while the admission limits bound how many streams or requests reach the PDP at all.

Example:

```yaml
io.sapl.node:
  limits:
    http:
      sse:
        max-concurrent-streams: 10000
      requests-per-second: 50000
    rsocket:
      max-connections: 1000
      max-streams-per-connection: 10000
      requests-per-second: 50000
```

### APIs of the Node

The node offers two APIs, both on by default. Each can be turned off on its own:

| API | Paths | Turn off |
|-----|-------|----------|
| PDP API: the SAPL HTTP API, the OpenID Authorization API and RSocket | `/api/pdp/*`, `/access/v1/*`, the RSocket port | `--no-pdp-api` or `io.sapl.node.pdp-api.enabled=false` |
| Attribute API: writes, reads, deletes, lists and counts the attribute values of the attribute repository of the PDP id of the client | `/api/attributes/*` | `--no-attribute-api` or `io.sapl.node.attribute-api.enabled=false` |

A turned off API answers `404` and is left out of the API reference at `/scalar`. Outside the OpenID Authorization API this `404` is a problem detail without a type, like that of any other path the node does not offer. The switches are checked at runtime, so they also work in the native image. The configuration of the PDPs is loaded in any case, so a node with only the Attribute API is administered with the same bundles and extensions as one that decides:

```shell
sapl server --no-pdp-api
```

A node with the Attribute API but without the PDP API warns at start, since no client gets a decision from the attribute values of a PDP id that uses the instance `volatile` there.

### Attribute Repositories

The attribute values of a PDP id live in an attribute repository instance of the node. The node builds its instances at start from the properties below `io.sapl.pdp.embedded.attribute-repositories`, shares each among every PDP id that uses it and closes them at shutdown. The instance `volatile` always exists. It keeps its values in the memory of the node, and they are lost when the node stops. Further instances keep their values in PostgreSQL (`postgres`), MongoDB (`mongo`) or Redis (`redis`), also a Redis Cluster, each in a database of its own. Several instances can have the same type:

```yaml
io.sapl.pdp.embedded.attribute-repositories:
  default: kundeb
  instances:
    volatile:
      max-value-bytes: 65536
    kundea:
      type: postgres
      host: db-a.example.com
      port: 5432
      database: sapl
      username: sapl
      password: ${KUNDEA_DB_PASSWORD}
      ssl-bundle: attribute-db
      pdp-ids:
        allow: [kundea, kundea-test]
    kundeb:
      type: postgres
      host: db-b.example.com
      port: 5432
      database: sapl
      username: sapl
      password: ${KUNDEB_DB_PASSWORD}
      pdp-ids:
        deny: [kundea]
    cache:
      type: redis
      host: localhost
      port: 6379
      allow-insecure-transport: true

spring.ssl.bundle.pem.attribute-db:
  truststore:
    certificate: file:/etc/sapl/attribute-db-ca.pem
```

| Property | Default | Description |
|----------|---------|-------------|
| `default` | `volatile` | The instance of a PDP id whose `pdp.json` names none. It must be enabled. |
| `instances.<name>` | | An instance. The name is lower case letters and digits and starts with a letter. |
| `type` | the name | `postgres`, `mongo` or `redis`. An instance named like its type needs none. `volatile` has no type. |
| `enabled` | `true` | A disabled instance is checked at start but not built, and no PDP id can use it. |
| `max-value-bytes` | `1048576` | The largest value, a whole number from `1` to what the database holds: 268435456 for Redis and for `volatile`, 134217728 for PostgreSQL and 16773120 for MongoDB. |
| `pdp-ids.allow` | | Only these PDP ids may use the instance. |
| `pdp-ids.deny` | | These PDP ids may not use the instance. `allow` and `deny` exclude each other. Without both every PDP id may use it. |
| `ssl-bundle` | | The Spring SSL bundle whose trust verifies the certificate of the database and whose options name the cipher suites and protocols of the connection. Without it the trust store of the JVM verifies it. |
| `allow-insecure-transport` | `false` | Connects to the database in clear text instead of TLS. |

The other properties of an instance name its database, as the READMEs of `attribute-repository-postgres`, `attribute-repository-mongo` and `attribute-repository-redis` list them. Secrets such as passwords come from environment variables or other property sources through placeholders. The node does not start with an unknown property, a value of the wrong type, a required property that is blank, a placeholder that cannot be resolved, a duration without a unit, an invalid name, an unknown type or one whose module is missing, `allow` and `deny` together, an entry of `allow` or `deny` that cannot be a PDP id, a `max-value-bytes` out of range, a `default` that names no enabled instance or an unknown `ssl-bundle`. The message names the instance and the property, never a value. A database that cannot be reached does not stop the start. The attributes of its instance are unavailable until it can be reached again, and it reconnects by itself.

An instance on a database connects with TLS and verifies the certificate of the database and its host name. Without an `ssl-bundle` the trust store of the JVM verifies the certificate, which the options `-Djavax.net.ssl.trustStore` and `-Djavax.net.ssl.trustStorePassword` replace by another one. The native image of the node carries the CA certificates of the JDK that built it as this trust store and takes the same two options at its start, in front of `server`. Only `allow-insecure-transport: true` lets it connect in clear text, and the node warns at start, naming the instance, that credentials and attribute values cross the network unprotected. `allow-insecure-transport` and `ssl-bundle` exclude each other.

With an `ssl-bundle` the connection enables only the cipher suites and protocols that the options of the bundle name, `spring.ssl.bundle.<type>.<name>.options.ciphers` and `options.enabled-protocols`. Without options the defaults of the JVM apply. The node does not start with options the JVM does not support. A database that shares no protocol or cipher suite with the options gets no connection, and the attributes of the instance are unavailable. The node reads the bundle once at start and does not follow a reload of the bundle, so a changed certificate or option takes effect with the next start. The driver of PostgreSQL reports a failed TLS handshake only as a failed connection with the SQL state `08006`, so the log of the node does not say whether the certificate, the host name or the protocol was refused. The log of the database does.

An environment variable for these properties starts with `IO_SAPL_PDP_EMBEDDED_ATTRIBUTEREPOSITORIES_`, without an underscore between `ATTRIBUTE` and `REPOSITORIES`, and names a property of an instance without its hyphens:

| Property | Environment variable |
|----------|----------------------|
| `default` | `IO_SAPL_PDP_EMBEDDED_ATTRIBUTEREPOSITORIES_DEFAULT` |
| `instances.kundea.type` | `IO_SAPL_PDP_EMBEDDED_ATTRIBUTEREPOSITORIES_INSTANCES_KUNDEA_TYPE` |
| `instances.kundea.max-value-bytes` | `IO_SAPL_PDP_EMBEDDED_ATTRIBUTEREPOSITORIES_INSTANCES_KUNDEA_MAXVALUEBYTES` |
| `instances.kundea.ssl-bundle` | `IO_SAPL_PDP_EMBEDDED_ATTRIBUTEREPOSITORIES_INSTANCES_KUNDEA_SSLBUNDLE` |
| `instances.kundea.allow-insecure-transport` | `IO_SAPL_PDP_EMBEDDED_ATTRIBUTEREPOSITORIES_INSTANCES_KUNDEA_ALLOWINSECURETRANSPORT` |
| `instances.kundea.pdp-ids.allow` | `IO_SAPL_PDP_EMBEDDED_ATTRIBUTEREPOSITORIES_INSTANCES_KUNDEA_PDPIDS_ALLOW`, a list separated by commas |

The node does not start with a setting below `io.sapl.pdp.embedded.attribute.repositories`, which is what `IO_SAPL_PDP_EMBEDDED_ATTRIBUTE_REPOSITORIES_` stands for, and names the right spelling. A variable that splits the name of a property of an instance, such as `..._KUNDEA_SSL_BUNDLE`, stops the start as an unknown property.

The field `attributeRepository` of the `pdp.json` of a PDP id names its instance, `default` applies without it. A configuration that names an unknown or disabled instance, or one that does not allow its PDP id, is rejected with a message that names the PDP id and the instance, and the PDP id keeps its last configuration. A new configuration only changes the instance the policies of the PDP id read. Nothing is built or closed, and the values in the instance before stay there. They are back when the PDP id uses that instance again. PDP ids that use the same instance never see the values of each other.

A change of the instance of a PDP id takes no values along. As soon as the new configuration is active, the policies of the PDP id read only the new instance and find there only what was written under this PDP id before. An attribute that was written only to the instance before has no value until it is written again. The Attribute API does not follow the change, since each of its requests names its instance. An operator plans the change of an instance accordingly and writes the values to the new instance.

Several nodes whose instances name the same database share its values. A change that one node writes through the Attribute API reaches the policies of every node, also of a node whose Attribute API is turned off. When several nodes write at once, the database puts the transactions of a PDP id into one order. Every node sees them in this order, and the last one decides the value. A transaction takes effect as a whole at every node. While values change fast, a stream of decisions may skip values in between and continues with the newest. The Attribute API has no conditional write, so two clients that read a value, change it and write it back at the same time lose one of the two changes. The instance `volatile` is not shared: every node has its own.

Every subscription that reads an attribute value gets all of it, so an instance takes a value of at most 1 MiB by default. The size counts the bytes of the value in UTF-8 as the database stores it: its JSON with one character in front, for example 6 bytes for the text `"abc"`. The address does not count. `max-value-bytes` sets another limit for every PDP id that uses the instance. A write of a larger value answers `413`, its detail names the limit in bytes, and nothing takes effect.

### The Attribute API

Every request of the Attribute API is a `POST` with a JSON object as body to `/api/attributes/<instance>/read`, `write`, `delete`, `list` or `count`, for example `/api/attributes/volatile/read`. The instance is the name of an attribute repository instance of the node. The node checks whether the PDP id of the client may use the instance the same way as for a `pdp.json`. A client that gets no instance under the name, because the node has none of this name or its PDP id may not use it, gets `404` with a problem detail of the type `https://sapl.io/problems/no-attribute-repository`, the same in both cases. A member the operation does not know is rejected with `400`. `write` and `delete` apply all their operations in one transaction. `list` and `count` take a filter on the name, the library, the entity, the arguments and their number. `ATTRIBUTE-API.md` of `sapl-node` describes every member.

The Attribute API answers a change with `204` once it took effect. A change waits at most 10 seconds for the database of the repository. If it could not take effect by then, the API answers `503` and the change never takes effect later, so sending it again is safe. Only a change that was on its way to the database when the connection broke may have taken effect before. A change the database can never store answers `413`, as does a body over `io.sapl.node.attribute-api.max-request-body-bytes`, which is refused before anything reaches the repository. A change the database refuses for its data answers `422`. A repository that cannot read or does not accept the change answers `503` with a `Retry-After` header.

Every error of the Attribute API is a problem detail of [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) as `application/problem+json`, with the `title` of the status, the `status` and a `detail` that says why. Two `404` have a `type`: that of an address without a value, `https://sapl.io/problems/no-attribute-value`, and that of an instance the caller does not get, `https://sapl.io/problems/no-attribute-repository`. The `404` of a node whose Attribute API is turned off has no type, so a client tells the three apart by the type and not by the status. The `sapl attributes` commands send the same requests:

```shell
sapl attributes write --url https://localhost:8443 --attribute-repository volatile --token sapl_a1b2c3_secret --entity '"alice"' --name user.role --value '"admin"' --ttl 60
sapl attributes read --url https://localhost:8443 --attribute-repository volatile --token sapl_a1b2c3_secret --entity '"alice"' --name user.role
sapl attributes list --url https://localhost:8443 --attribute-repository volatile --token sapl_a1b2c3_secret --filter '{"library":"user"}' --limit 10
sapl attributes count --url https://localhost:8443 --attribute-repository volatile --token sapl_a1b2c3_secret --filter '{"environment":true}'
sapl attributes delete --url https://localhost:8443 --attribute-repository volatile --token sapl_a1b2c3_secret --entity '"alice"' --name user.role
sapl attributes write --url https://localhost:8443 --attribute-repository volatile --token sapl_a1b2c3_secret -f operations.json
```

Every option that takes JSON, `--entity`, `--arguments`, `--value` and `--filter` included, must be exactly one JSON value. A text is written in quotes, so `--entity alice` is a usage error and `--entity '"alice"'` is the text `alice`. `--url` defaults to the environment variable `SAPL_URL`, else to `https://localhost:8443`. A URL without TLS is refused, since attribute values and credentials can be read and changed on the network. A node without TLS, such as the node on `localhost:8080` out of the box, needs `--insecure` and its `http://` URL given with `--url`. `--insecure` also skips the verification of the TLS certificate. Use it only during development. A usage error exits with `2` and sends nothing. A request the API rejects, or a node that cannot be reached, exits with `1`. A change exits with `0` only once it took effect. A change that could not take effect in time is rejected with `503` and exits with `1`.

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `io.sapl.node.pdp-api.enabled` | `boolean` | `true` | Turns the SAPL HTTP API, the OpenID Authorization API and RSocket on or off. |
| `io.sapl.node.attribute-api.enabled` | `boolean` | `true` | Turns the Attribute API on or off. |
| `io.sapl.node.attribute-api.max-arguments` | `int` | `50` | The most arguments of one attribute address. More are rejected with `400`. |
| `io.sapl.node.attribute-api.max-limit` | `int` | `1000` | The most values of one page of `list`, and the size of a page without `limit`. |
| `io.sapl.node.attribute-api.max-request-body-bytes` | `long` | `1048576` | The largest request body of the Attribute API in bytes. A larger body is refused with `413` before anything reaches the repository: a declared `Content-Length` over the limit before the body is read, a chunked body once the limit is crossed. The default of 1 MiB fits ordinary attribute values and batches of them. An operator who writes larger values raises it. |

### OpenID Authorization API Properties

The OpenID Authorization API binding at `/access/v1/evaluation` is enabled by default and shares the authentication configuration with the rest of the HTTP transport. Use `io.sapl.node.openid-authz-api.enabled=false` to disable it. It is also off while the PDP API is off. A disabled binding answers `404`.

Before SAPL Node 4.1.0 prerelease builds used `io.sapl.server.openid-authz-api.enabled`. That legacy key is not read anymore. Update deployments to the `io.sapl.node` property before upgrading.

One additional knob caps request body size:

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `io.sapl.node.openid-authz-api.enabled` | `boolean` | `true` | Enables the OpenID Authorization API 1.0 binding. |
| `io.sapl.node.http.max-request-body-bytes` | `long` | `65536` | Caps the request body size on the HTTP PDP endpoints, covering both `/api/pdp/*` and the OpenID Authorization API on `/access/v1/*`. Requests exceeding the limit are rejected with `413 Content Too Large`: a declared `Content-Length` over the limit is rejected before any body bytes are read, and a chunked body sent without a `Content-Length` is aborted with the same status once the limit is crossed while reading. Authorization subscriptions are small (typically below 1 KiB); raise only when policies routinely receive large `properties` maps. Mirrors the `io.sapl.node.rsocket.max-inbound-payload-size` guard on the RSocket transport. |

### CLI Argument Overrides

Any property can be passed as a command line argument using Spring Boot's `--property=value` syntax:

```shell
sapl --io.sapl.pdp.embedded.pdp-config-type=BUNDLES --io.sapl.pdp.embedded.policies-path=/opt/bundles
```

In Docker, set the equivalent environment variable:

```shell
docker run -e IO_SAPL_NODE_ALLOWNOAUTH=true ghcr.io/heutelbeck/sapl-node:5.0.0-SNAPSHOT
```

### Spring Profiles

Spring profiles allow environment specific configuration overrides. Activate a profile at startup:

```shell
sapl --spring.profiles.active=docker
```

Place a `application-docker.yml` in the config directory. Properties in the profile file override the defaults from `application.yml`. This is useful for toggling TLS, authentication modes, or log levels between development and production environments.

### Default Configuration

SAPL Node ships with a fail-closed default: out of the box no authentication mode is enabled and the server refuses to start. Configure at least one credential mode (or `allow-no-auth: true`) before launching. Place `.sapl` files in the working directory and start the server with the chosen auth setup. The PDP monitors the directory and reloads on changes.

The `pdp.json` file is optional. When absent, the PDP uses the default combining algorithm (`PRIORITY_DENY` with `DENY` default and `PROPAGATE` error handling).

The effective defaults are:

```yaml
io.sapl:
  pdp.embedded:
    pdp-config-type: DIRECTORY
    config-path: .
    policies-path: .
    metrics-enabled: true
  node:
    allow-no-auth: false
    allow-basic-auth: false
    allow-api-key-auth: false
    allow-oauth2-auth: false

server:
  address: 127.0.0.1
  port: 8080
  ssl:
    enabled: false
```

The server binds to `127.0.0.1` (localhost only). This is safe for development. For container or network deployments, set `server.address: 0.0.0.0`.

For local exploration without configuring credentials, override the auth default at startup:

```shell
sapl --io.sapl.node.allow-no-auth=true
```

### Package and Docker Defaults

Linux packages (DEB/RPM) and the Docker image default to `BUNDLES` mode with signature verification enabled. This is the secure production default. The node will not start until bundle security is configured: either provide a public key for signature verification or explicitly set `bundle-security.allow-unsigned: true`.

To deploy your first bundle:

```shell
sapl bundle keygen -o signing
sapl bundle create -i ./policies -o /var/lib/sapl/default.saplbundle -k signing.pem
```

Then configure the public key in `application.yml`:

```yaml
io.sapl.pdp.embedded:
  bundle-security:
    public-key-path: /etc/sapl/signing.pub
```

The PDP detects the new bundle automatically and begins serving decisions.

To opt out of signature verification during evaluation, set `bundle-security.allow-unsigned: true`. The node logs a warning on every startup when signature verification is disabled.

### Production Configuration

This configuration uses signed bundles with API key authentication, TLS, and metrics. For the full hardened version with cipher suites and interface binding, see [Security](../7_6_Security/).

```yaml
io.sapl:
  pdp.embedded:
    pdp-config-type: BUNDLES
    policies-path: /opt/sapl/bundles
    metrics-enabled: true
    bundle-security:
      public-key-path: /opt/sapl/keys/signing.pub

  node:
    allow-api-key-auth: true
    users:
      - id: "service-a"
        pdp-id: "default"
        api-key-id: "<from-generator>"
        api-key: "$argon2id$v=19$m=16384,t=2,p=1$..."

server:
  port: 8443
  ssl:
    enabled: true
    key-store: file:/opt/sapl/tls/keystore.p12
    key-store-password: "${KEYSTORE_PASSWORD}"
    key-store-type: PKCS12
```

Generate the API key hash with `sapl generate apikey --id service-a --pdp-id default`. The command prints the Argon2 encoded value for the configuration and the plaintext key for the client. See [Getting Started](../7_1_GettingStarted/) for the full CLI reference.

### Runtime and Latency Tuning

SAPL Node ships as a native binary and as a JVM application. The native binary starts in milliseconds and has a small memory footprint. It suits most deployments and is the default for the Linux packages. It uses GraalVM's serial garbage collector, which is fine for typical workloads.

For latency-sensitive or high-throughput deployments, run the JVM build. On the JVM you can use a low-pause garbage collector that keeps garbage collection off the request-latency tail. ZGC is the recommended choice.

```bash
java -XX:+UseZGC -jar sapl-node.jar server
```

You can also set it through the environment, which the JVM reads even when started with `java -jar`.

```bash
JAVA_TOOL_OPTIONS="-XX:+UseZGC" java -jar sapl-node.jar server
```

The Docker image runs the JVM build and enables ZGC by default, so containerized deployments get low-pause collection with no extra configuration. Heap size is derived automatically from the container memory limit.

Garbage collection is the dominant source of tail latency in any managed runtime. The default throughput collector (G1) can pause for tens of milliseconds or more under load, and those pauses show up at the high percentiles such as p99 and p99.9. A concurrent collector such as ZGC keeps pauses below a millisecond at a small cost to peak throughput. For an authorization server on the request path, predictable tail latency is usually the better trade.

### Minimal Native Images (-min)

Alongside the original JVM image, SAPL Node publishes minimal native images. The `ghcr.io/heutelbeck/sapl-node:<version>-min` tag is a multi architecture manifest for amd64 and arm64. Use `ghcr.io/heutelbeck/sapl-node:<version>-min-amd64` to pin x86_64 deployments. Use `ghcr.io/heutelbeck/sapl-node:<version>-min-arm64` to pin ARM64 deployments.

The minimal images package the static native binary on a `distroless/static` base. There is no JVM, no shell, no package manager, and no libc the binary depends on, which minimizes both image size and attack surface.

The original image runs the JVM build on a buildpack base. It enables ZGC, supports runtime extension jars in `/pdp/data/lib`, and is about 436 MB. The minimal native image runs the native binary on `distroless/static`, uses the serial collector, does not support runtime extension jars, and is about 180 MB. Both images run as a nonroot user.

The minimal native image is compatible with the JVM image. It uses the same mount point (`/pdp/data`), the same Spring profile (`docker`), the same ports (8080 and 7000), and the same environment variable configuration. Mount policies, configuration, and TLS material exactly as for the JVM image.

The one difference is runtime loadable extensions. A native binary is compiled ahead of time with a closed world, so it cannot load third party PIP or function library jars at runtime. Deployments that drop extension jars into `/pdp/data/lib` must use the JVM image, or build a custom native image with the extensions compiled in.

Because the native binary has no JIT and uses the serial collector, it has a lower performance ceiling under sustained load. Use the JVM image with ZGC when throughput and low tail latency matter most. Use the minimal native image when small footprint, fast startup, and minimal attack surface matter most.
