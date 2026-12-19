---
layout: default
title: HTTP and RSocket API
parent: SDKs and APIs
nav_order: 601
---

## HTTP and RSocket API

The SAPL PDP server exposes two network APIs for authorization decisions: HTTP/JSON and RSocket. Both offer the same five operations with identical semantics. HTTP is the default and works with any HTTP client. RSocket is an optional high-performance transport over persistent TCP or Unix domain socket connections. Its payloads are in the SAPL binary format or in protobuf.

## HTTP API

The HTTP API requires no SDK. Any application that can make HTTP requests can use the PDP.

All endpoints accept `POST` requests with `application/json` bodies. Streaming endpoints return `text/event-stream` (Server-Sent Events). One-shot endpoints return `application/json`. All endpoints are located under a shared base URL, typically `https://<host>:<port>/api/pdp/`.

### Endpoint Overview

| Endpoint | Method | Response Content-Type | Behavior |
|----------|--------|----------------------|----------|
| `/api/pdp/decide` | POST | `text/event-stream` | Streaming decisions for a single subscription |
| `/api/pdp/decide-once` | POST | `application/json` | One-shot decision for a single subscription |
| `/api/pdp/multi-decide` | POST | `text/event-stream` | Streaming individual decisions for multiple subscriptions |
| `/api/pdp/multi-decide-all` | POST | `text/event-stream` | Streaming batch decisions for multiple subscriptions |
| `/api/pdp/multi-decide-all-once` | POST | `application/json` | One-shot batch decisions for multiple subscriptions |

### Authentication

All endpoints require authentication. SAPL Node supports four authentication modes that can be combined:

| Mode | Header | Configuration |
|------|--------|--------------|
| Unauthenticated | (none) | `allowNoAuth: true` (development only) |
| Basic Auth | `Authorization: Basic ...` | `allowBasicAuth: true` + user entries |
| API Key | `Authorization: Bearer sapl_...` | `allowApiKeyAuth: true` + user entries |
| OAuth2 / JWT | `Authorization: Bearer <jwt>` | `allowOauth2Auth: true` + issuer URI |

Generate credentials with the SAPL CLI:

```shell
sapl generate basic --id service-a --pdp-id default
sapl generate apikey --id service-b --pdp-id production
```

For full authentication configuration, TLS setup, and multi-tenant routing, see [Security](../7_6_Security/).

### Authorization Subscription Format

A single authorization subscription is a JSON object with three required fields and two optional fields:

```json
{
  "subject": {
    "username": "alice",
    "role": "doctor",
    "department": "cardiology"
  },
  "action": "read",
  "resource": {
    "type": "patient_record",
    "patientId": 123
  },
  "environment": {
    "timestamp": "2025-10-06T14:30:00Z",
    "ipAddress": "192.168.1.42"
  },
  "secrets": {
    "jwt": "ENC[...]"
  }
}
```

- **subject** (required): Who is making the request. Any JSON value (string, number, object, array, Boolean, or null).
- **action** (required): What operation is being attempted. Any JSON value.
- **resource** (required): What is being accessed. Any JSON value.
- **environment** (optional): Additional context such as time, location, or IP address. Any JSON value.
- **secrets** (optional) holds a JSON object of sensitive data for Policy Information Points, such as tokens, API keys and credentials. Logs and traces show the names and replace values with `REDACTED`. See [The Secrets Field](../2_1_AuthorizationSubscriptions/#the-secrets-field).

By default, seal every scalar value with `sapl secrets seal` for a key of the node. The example abbreviates the sealed token as `ENC[...]`. The node returns `400` if any leaf is in clear text, damaged or sealed for an unknown key.

With `io.sapl.node.usePlaintextSubscriptionSecrets=true`, the node passes all values to Policy Information Points unchanged, even valid `ENC[...]` tokens. Both modes accept an empty object and return `400` for a non-object `secrets` field.

For the full subscription format, see [Authorization Subscriptions](../2_1_AuthorizationSubscriptions/).

### Authorization Decision Format

Every endpoint returns authorization decisions as JSON objects:

```json
{
  "decision": "PERMIT",
  "obligations": [
    {
      "type": "log_access",
      "message": "Patient record accessed by alice"
    }
  ],
  "advice": [
    {
      "type": "notify",
      "channel": "audit"
    }
  ],
  "resource": {
    "type": "patient_record",
    "patientId": 123,
    "name": "***REDACTED***"
  }
}
```

- **decision** (always present): One of `PERMIT`, `DENY`, `SUSPEND`, `INDETERMINATE`, or `NOT_APPLICABLE`. See [Authorization Decisions](../2_3_AuthorizationDecisions/) for the per-decision PEP semantics, including the `SUSPEND` pause-vs-terminal distinction.
- **obligations** (optional): An array of JSON objects. Instructions the PEP **must** enforce before acting on the decision. If a PEP cannot fulfill any obligation, it must deny access regardless of the decision.
- **advice** (optional): An array of JSON objects. Suggestions the PEP **should** follow but may ignore without affecting the authorization outcome.
- **resource** (optional): A JSON value that replaces the original resource data (e.g., with fields redacted or transformed).

A minimal decision contains only the `decision` field:

```json
{
  "decision": "DENY"
}
```

For details on how PEPs must handle obligations and advice, see [Authorization Decisions](../2_3_AuthorizationDecisions/).

### Single Subscription Endpoints

#### Decide (Streaming)

```
POST {baseURL}/decide
Content-Type: application/json
Accept: text/event-stream
```

Returns an initial decision, then pushes updated decisions whenever policies, attributes, or conditions change. Each SSE event contains a complete authorization decision in its `data` field. The server may send SSE comment events (`: keepAlive`) to keep the connection alive. The client must close the connection to stop receiving updates.

**Request body:**

```json
{
  "subject": "alice",
  "action": "read",
  "resource": "document"
}
```

**Response** (Server-Sent Events, one event per decision change):

```
data: {"decision":"PERMIT"}

data: {"decision":"DENY","obligations":[{"type":"log_access","reason":"policy changed"}]}

: keep-alive
```

**Example with curl:**

```shell
curl -N -X POST http://localhost:8080/api/pdp/decide \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer sapl_..." \
  -d '{"subject":"alice","action":"read","resource":"document"}'
```

**Example with the SAPL CLI** (streams decisions as NDJSON):

```shell
sapl decide --remote --insecure --url http://localhost:8080 --token sapl_... \
  -s '"alice"' -a '"read"' -r '"document"'
```

A plaintext `http://` connection is refused by default, with or without credentials. The `--insecure` flag accepts that risk for local development. Drop it and use an `https://` URL in production.

#### Decide Once (One-Shot)

```
POST {baseURL}/decide-once
Content-Type: application/json
Accept: application/json
```

Returns a single authorization decision and closes the connection. Use this for request-response scenarios where continuous updates are not needed.

**Request body:**

```json
{
  "subject": { "username": "alice", "role": "doctor" },
  "action": "read",
  "resource": { "type": "patient_record", "patientId": 123 }
}
```

**Response:**

```json
{
  "decision": "PERMIT",
  "obligations": [
    {
      "type": "log_access",
      "message": "Patient record accessed"
    }
  ]
}
```

**Example with the SAPL CLI:**

```shell
sapl decide-once --remote --insecure --url http://localhost:8080 --token sapl_... \
  -s '{"username":"alice","role":"doctor"}' -a '"read"' -r '{"type":"patient_record","patientId":123}'
```

The `sapl check` command returns an exit code instead of JSON output, making it suitable for shell scripts and CI/CD pipelines:

```shell
sapl check --remote --insecure --url http://localhost:8080 --token sapl_... \
  -s '"alice"' -a '"read"' -r '"document"' && echo "PERMIT"
```

For the full CLI reference, see [Command Line](../7_9_CommandLine/).

### Multi-Subscription Endpoints

Multi-subscriptions bundle multiple authorization subscriptions into a single request. This is useful when a PEP needs to evaluate several authorization questions at once, for example when rendering a UI that shows multiple resources with different access levels.

A multi-subscription is a JSON object mapping client-chosen subscription IDs to individual authorization subscriptions:

```json
{
  "read-patient-record": {
    "subject": { "username": "alice", "role": "doctor" },
    "action": "read",
    "resource": { "type": "patient_record", "patientId": 123 }
  },
  "write-clinical-notes": {
    "subject": { "username": "alice", "role": "doctor" },
    "action": "write",
    "resource": { "type": "clinical_notes", "patientId": 123 }
  },
  "delete-audit-log": {
    "subject": { "username": "alice", "role": "doctor" },
    "action": "delete",
    "resource": { "type": "audit_log" }
  }
}
```

Each key is a unique subscription ID chosen by the PEP. Each value is a standard authorization subscription with `subject`, `action`, `resource`, and optionally `environment` and `secrets`.

#### Multi Decide (Streaming Individual)

```
POST {baseURL}/multi-decide
Content-Type: application/json
Accept: text/event-stream
```

Returns individual decisions as they change, each tagged with its subscription ID. Only subscriptions whose decisions actually changed emit updates. This is efficient when most decisions remain stable.

**Response** (Server-Sent Events, one event per changed decision):

```
data: {"subscriptionId":"read-patient-record","decision":{"decision":"PERMIT"}}

data: {"subscriptionId":"write-clinical-notes","decision":{"decision":"PERMIT","obligations":[{"type":"log_access"}]}}

data: {"subscriptionId":"delete-audit-log","decision":{"decision":"DENY"}}

data: {"subscriptionId":"write-clinical-notes","decision":{"decision":"DENY"}}
```

Each event contains a `subscriptionId` identifying which subscription the decision belongs to, and a `decision` object with the authorization decision including any obligations, advice, or resource transformations.

#### Multi Decide All (Streaming Batch)

```
POST {baseURL}/multi-decide-all
Content-Type: application/json
Accept: text/event-stream
```

Returns all decisions as a single object whenever any decision changes. Each message contains the complete current state of all decisions.

**Response** (Server-Sent Events, one event per change to any decision):

```
data: {"read-patient-record":{"decision":"PERMIT"},"write-clinical-notes":{"decision":"PERMIT","obligations":[{"type":"log_access"}]},"delete-audit-log":{"decision":"DENY"}}

data: {"read-patient-record":{"decision":"PERMIT"},"write-clinical-notes":{"decision":"DENY"},"delete-audit-log":{"decision":"DENY"}}
```

This format is simpler to process than individual updates because each message is a complete snapshot. The trade-off is that every message repeats all decisions, even those that have not changed.

#### Multi Decide All Once (One-Shot Batch)

```
POST {baseURL}/multi-decide-all-once
Content-Type: application/json
Accept: application/json
```

Returns all decisions as a single JSON object and closes the connection. The format is identical to the streaming batch endpoint, but the connection closes after the first response.

**Response:**

```json
{
  "read-patient-record": {
    "decision": "PERMIT"
  },
  "write-clinical-notes": {
    "decision": "PERMIT",
    "obligations": [
      {
        "type": "log_access",
        "message": "Clinical notes accessed"
      }
    ]
  },
  "delete-audit-log": {
    "decision": "DENY"
  }
}
```

All multi-subscription decisions may include optional `resource`, `obligations`, and `advice` fields, as described in [Authorization Decisions](../2_3_AuthorizationDecisions/).

### OpenID Authorization API 1.0

In addition to the native endpoints above, the node exposes `POST /access/v1/evaluation` as a binding for the [OpenID Authorization API 1.0](https://openid.net/specs/authorization-api-1_0-01.html). It is a strict subset of the native API: a single one-shot evaluation per request, Boolean decision, no streaming or batching.

The Boolean is `true` only for a `PERMIT` that carries no obligations and no transformed resource. `DENY`, `INDETERMINATE`, `NOT_APPLICABLE`, `SUSPEND` and any `PERMIT` carrying obligations or a transformed resource all map to `false`, so a vanilla OpenID PEP that ignores the response `context` cannot accidentally grant access that depended on PEP-side enforcement. Whenever the Boolean is `false` the response also carries a `reason_admin` (technical: `INDETERMINATE`, `PERMIT`-needs-enforcement) or `reason_user` (subject-facing: `DENY`, `NOT_APPLICABLE`, `SUSPEND`) field per the OpenID spec.

SAPL-aware clients read the response `context.sapl.*` for the full picture: the SAPL verb under `context.sapl.decision`, and any `context.sapl.{obligations,advice,resource}` slots that were populated.

### Error Handling

A PEP encountering connectivity issues or errors with the PDP server must treat this as an `INDETERMINATE` decision and deny access. The PEP should reconnect using an exponential backoff strategy to avoid overloading the PDP.

The node answers a request it refuses with a problem detail of [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) as `application/problem+json`, also when the client accepts only `text/event-stream`. It has the `title` of the status, the `status` and, where the status does not say all, a `detail` that says why. It has no `type`, which stands for `about:blank`:

```json
{"title": "Bad Request", "status": 400, "detail": "Malformed authorization subscription."}
```

This holds for a subscription that cannot be read (`400`), refused secrets (`400`), failed authentication (`401`), a path the node does not offer (`404`), another method than `POST` (`405`, with an `Allow` header that names `POST`), a body over `maxRequestBodyBytes` (`413`), the request rate (`429`), the number of streams (`503`) and an unexpected error (`500`), the request rate and the number of streams with a `Retry-After` header. The `detail` is a fixed sentence of the node and never names internals. The OpenID Authorization API under `/access/v1` follows its own specification and answers errors as before, without a problem detail.

A `401` of the SAPL HTTP API and of the OpenID Authorization API names in `WWW-Authenticate` every kind of credentials the node accepts, HTTP Basic first, then `Bearer` for OAuth2 and API keys. With OAuth2 the `Bearer` challenge is the one of OAuth2. A request with the header `X-Requested-With: XMLHttpRequest` is not asked for HTTP Basic, so a browser shows no login dialog.

### Keep-Alive

Streaming connections use periodic SSE comment events (`: keepAlive`) to prevent firewalls and proxies from closing idle connections and to let the server detect clients that drop without closing. A PEP should treat a prolonged absence of any events (decisions or keep-alives) as a connection failure.

### Reverse Proxy Configuration

The streaming endpoints (`/api/pdp/decide`, `/api/pdp/multi-decide`, `/api/pdp/multi-decide-all`) use SSE over long-lived HTTP POST connections. Default proxy configurations buffer responses and time out idle connections, both of which break SSE streaming.

Requirements for any reverse proxy in front of SAPL Node:

1. **Disable response buffering.** SSE events must be flushed immediately.
2. **Set a long read timeout.** Streaming connections stay open indefinitely.
3. **Preserve chunked transfer encoding.** Do not add `Content-Length` headers to streaming responses.
4. **Forward the HTTP method.** All PDP endpoints use POST.

SAPL Node sends periodic keep-alive frames on idle connections, every 15 seconds by default:

```yaml
io.sapl.node:
  keepAlive: 15
```

Set the proxy read timeout above this interval (e.g., 60 seconds). Keep-alive is always on and cannot be disabled. See [Configuration](../7_2_Configuration/) for the property reference.

#### nginx

```nginx
location /api/pdp/ {
    proxy_pass http://127.0.0.1:8080;
    proxy_buffering off;
    proxy_cache off;
    proxy_read_timeout 3600s;
    proxy_set_header Connection '';
    proxy_http_version 1.1;
    chunked_transfer_encoding on;
}

location /actuator/ {
    proxy_pass http://127.0.0.1:8080;
}
```

#### Apache

Enable `mod_proxy` and `mod_proxy_http`. Disable response buffering for the PDP path:

```apache
ProxyPass /api/pdp/ http://127.0.0.1:8080/api/pdp/
ProxyPassReverse /api/pdp/ http://127.0.0.1:8080/api/pdp/
SetEnv proxy-sendchunked 1
SetEnv proxy-sendcl 0
ProxyTimeout 3600

ProxyPass /actuator/ http://127.0.0.1:8080/actuator/
ProxyPassReverse /actuator/ http://127.0.0.1:8080/actuator/
```

The one-shot endpoints (`/api/pdp/decide-once`, `/api/pdp/multi-decide-all-once`) and actuator endpoints work with default proxy settings.

### Server Implementation

The SAPL Policy Engine ships with **SAPL Node**, a standalone PDP server. SAPL Node supports filesystem directories, signed bundles, and remote bundle fetching as policy sources. It is available as a Docker container and as a native binary. See [SAPL Node](../7_0_SaplNode/) for deployment and configuration.

## RSocket API

The RSocket API provides the same five operations as HTTP with binary payloads over persistent TCP or Unix domain socket (UDS) connections. It is significantly faster than HTTP/JSON for high-throughput workloads. RSocket is enabled by default on port 7000, bound to `127.0.0.1`. For server configuration, see [Configuration](../7_2_Configuration/#rsocket-properties).

### Wire Format

Each RSocket payload has two parts:

- **Metadata**: the route name as a UTF-8 string (e.g., `"decide-once"`)
- **Data**: the request or response message, in the data format of the connection

No composite metadata. The route string alone determines the operation.

### Data Formats

The data MIME type of the SETUP frame selects the data format of all payloads of a connection, requests and responses. It is compared byte for byte.

| Data MIME type | Data format |
|----------------|-------------|
| `application/vnd.sapl.binary` | The SAPL binary format, version 1. A compact encoding that the server reads and writes faster than protobuf, specified in [SAPL Binary Format](../6_13_BinaryFormat/). Every payload starts with the byte `0x00`, the version of the format, which no protobuf message starts with. The one exception is a decision without obligations, advice and resource, which is a single byte or the empty payload. |
| `application/binary` | Protobuf, see below. This is the default of rsocket-java, sent by clients that set no data MIME type. |
| `application/x-protobuf` | Protobuf, the same as `application/binary`. |

The server refuses a connection with any other data MIME type with an `UNSUPPORTED_SETUP` error frame.

The SAPL clients choose the format in one of three ways:

| Client format | Behavior |
|---------------|----------|
| automatic (default) | The client speaks the SAPL binary format. If the server does not speak it, the client falls back to protobuf. |
| binary only | The client speaks the SAPL binary format and never falls back. A server that refuses the format yields `INDETERMINATE` decisions. |
| protobuf only | The client speaks protobuf and never tries the SAPL binary format. |

In the automatic format, a client takes two answers of the server as a refusal of the SAPL binary format. One is the `UNSUPPORTED_SETUP` error for the SETUP frame. The other is an `INVALID` error for the first request of a connection, which is how a server answers that reads protobuf whatever the data MIME type. The client then sends the request again in protobuf on a new connection and logs one warning. It decides this once per server and keeps protobuf for as long as it lives: every further connection is opened in protobuf and every request is encoded directly in protobuf. A new client tries the SAPL binary format again, so an application picks up the binary format of an upgraded server when it is restarted.

A client keeps a pool of connections to the server, one unless configured. A request goes to the connection with the fewest requests in flight, and a stream stays on the connection it was opened on. A connection that is lost is reopened in the background while the others serve. A request whose connection ended before it answered is sent again at once on another connection, once more per connection of the pool at most and within the timeout of the request. This applies to one-shot requests and to the opening of a stream, and only to errors that end the connection, never to a timeout or to an error of the request itself. If that fails too, the decision is `INDETERMINATE`. A stream that fails after its first decision subscribes again with a backoff.

The SAPL Node command line selects the transport and format of its remote commands with options that exclude each other:

| Option | Transport and format |
|--------|----------------------|
| `--json` | HTTP with JSON. This is the default. |
| `--rsocket` | RSocket with the automatic format. |
| `--binary` | RSocket with the SAPL binary format only. |
| `--protobuf` | RSocket with protobuf only. |

`--host`, `--port`, `--rsocket-tls` and `--no-rsocket-tls` require one of the three RSocket options, and `--url` cannot be combined with them.

The `loadtest` command takes the same options. With `--rsocket` it asks the server once whether it speaks the SAPL binary format and then runs the whole test in one format.

### Protobuf Specification

The wire format is defined by two `.proto` files shipped in the `sapl-api-codecs` module. These are the platform-independent specification. Any language with a protobuf compiler and an RSocket client library can build a compatible client from them.

#### Service Definition (`sapl_service.proto`)

```protobuf
service PolicyDecisionPointService {
  rpc Decide(AuthorizationSubscription) returns (stream AuthorizationDecision);
  rpc DecideOnce(AuthorizationSubscription) returns (AuthorizationDecision);
  rpc MultiDecide(MultiAuthorizationSubscription) returns (stream IdentifiableAuthorizationDecision);
  rpc MultiDecideAll(MultiAuthorizationSubscription) returns (stream MultiAuthorizationDecision);
  rpc MultiDecideAllOnce(MultiAuthorizationSubscription) returns (MultiAuthorizationDecision);
}
```

#### Message Definitions (`sapl_types.proto`)

```protobuf
message AuthorizationSubscription {
  Value subject = 1;
  Value action = 2;
  Value resource = 3;
  Value environment = 4;
  Value secrets = 5;
}

message AuthorizationDecision {
  Decision decision = 1;
  ArrayValue obligations = 2;
  ArrayValue advice = 3;
  Value resource = 4;
}

enum Decision {
  INDETERMINATE = 0;
  PERMIT = 1;
  DENY = 2;
  NOT_APPLICABLE = 3;
  SUSPEND = 4;
}

message Value {
  oneof kind {
    NullValue null_value = 1;
    bool bool_value = 2;
    string number_value = 3;      // BigDecimal as string for precision
    string text_value = 4;
    ArrayValue array_value = 5;
    ObjectValue object_value = 6;
    bool undefined_value = 7;
    ErrorValue error_value = 8;
  }
}

message MultiAuthorizationSubscription {
  repeated IdentifiableAuthorizationSubscription subscriptions = 1;
}

message MultiAuthorizationDecision {
  map<string, AuthorizationDecision> decisions = 1;
}
```

Numbers are encoded as decimal strings to preserve arbitrary precision. `INDETERMINATE` is enum value 0 so that uninitialized proto3 fields default to the safe denial state.

### Operations

| Route | RSocket Pattern | Request | Response |
|-------|----------------|---------|----------|
| `decide` | Request-Stream | `AuthorizationSubscription` | `AuthorizationDecision` (stream) |
| `decide-once` | Request-Response | `AuthorizationSubscription` | `AuthorizationDecision` |
| `multi-decide` | Request-Stream | `MultiAuthorizationSubscription` | `IdentifiableAuthorizationDecision` (stream) |
| `multi-decide-all` | Request-Stream | `MultiAuthorizationSubscription` | `MultiAuthorizationDecision` (stream) |
| `multi-decide-all-once` | Request-Response | `MultiAuthorizationSubscription` | `MultiAuthorizationDecision` |

Streaming operations push updated decisions whenever policies, attributes, or context change. Unlike HTTP SSE, RSocket streams support native backpressure.

### Authentication

Authentication is performed once during the RSocket connection setup frame, not per request. Credentials are encoded in the setup frame's metadata using the RSocket authentication metadata extension.

| Method | Metadata Encoding |
|--------|-------------------|
| Basic Auth | `AuthMetadataCodec.encodeSimpleMetadata()` |
| API Key / Bearer Token | `AuthMetadataCodec.encodeBearerMetadata()` |

If authentication fails, the server rejects the setup with a `REJECTED_SETUP` error frame.

### Connection Lifecycle

RSocket connections are persistent. Connection lifetime is bounded by credential expiry (JWT `exp` claim) and an optional server-configured maximum. The effective lifetime is the minimum of these two bounds. Expired connections are disposed by the server. Clients must reconnect.

### Error Handling

A request the server cannot read, or one to an unknown route, ends with an `INVALID` error. A subscription whose secrets the node refuses ends with a `REJECTED` error, for the same reasons the HTTP API answers `400`. A decision that fails to evaluate or to encode is `INDETERMINATE`.

### Comparison

| Aspect | HTTP | RSocket |
|--------|------|---------|
| Serialization | JSON | SAPL binary format or protobuf |
| Streaming | Server-Sent Events | Native RSocket streams |
| Connection | Per-request or multiplexed | Persistent TCP or UDS |
| Authentication | Per-request HTTP headers | Once at connection setup |
| Backpressure | None (SSE) | Native flow control |
| Interoperability | Any HTTP client | Requires an RSocket library and protobuf or an implementation of the SAPL binary format |
