# SAPL Node

SAPL Node is a lightweight Policy Decision Point (PDP) server that provides authorization decisions via HTTP API using the Streaming Attribute Policy Language (SAPL). It supports hot-reloading of policies, signed policy bundles, multi-tenant routing, and multiple authentication schemes.

## Prerequisites

- JDK 21 or later
- Maven 3.9 or later (when building from source)

## Building from Source

```shell
git clone https://github.com/heutelbeck/sapl-policy-engine.git
cd sapl-policy-engine
mvn install -DskipTests
```

The executable JAR is at `sapl-node/target/sapl-node-5.0.0-SNAPSHOT.jar`.

## Quick Start

The following walkthrough uses the CLI tools to set up a working SAPL Node from scratch.

### 1. Write a Policy

Create a directory for your policies:

```shell
mkdir -p ~/sapl/policies
```

Create `~/sapl/policies/pdp.json`:

```json
{
  "algorithm": {
    "votingMode": "PRIORITY_PERMIT",
    "defaultDecision": "DENY",
    "errorHandling": "PROPAGATE"
  },
  "variables": {}
}
```

Create `~/sapl/policies/permit-read.sapl`:

```
policy "permit-read"
permit
    action == "read";
```

### 2. Create a Policy Bundle

```shell
sapl bundle create \
  -i ~/sapl/policies \
  -o ~/sapl/policies/default.saplbundle
```

Output:

```
Created bundle: /home/user/sapl/policies/default.saplbundle (1 policies)
Configuration ID: bundle@a1b2c3d4e5f60718
```

The configuration id identifies this publication in health endpoints and
decision logs. It is recorded in the bundle manifest: pass
`--configuration-id` to set it explicitly, or a content-derived id of the
form `bundle@<hash16>` is used. The id is printed on stdout for CI or
agent capture.

### 3. Generate Signing Keys

```shell
sapl bundle keygen \
  -o ~/sapl/signing-key
```

Output:

```
Generated Ed25519 keypair:
  Private key: /home/user/sapl/signing-key.pem
  Public key:  /home/user/sapl/signing-key.pub
```

Keep the private key secure. The server uses the public key to verify bundles.

### 4. Sign the Bundle

```shell
sapl bundle sign \
  -b ~/sapl/policies/default.saplbundle \
  -k ~/sapl/signing-key.pem \
  --key-id prod-2026
```

Output:

```
Signed bundle: /home/user/sapl/policies/default.saplbundle (key-id: prod-2026)
```

### 5. Verify the Bundle

```shell
sapl bundle verify \
  -b ~/sapl/policies/default.saplbundle \
  -k ~/sapl/signing-key.pub
```

Output:

```
Verification successful
  Key ID: prod-2026
  Created: 2026-02-07T14:13:24.414521581Z
  Files verified: 2
```

### 6. Inspect a Bundle

```shell
sapl bundle inspect \
  -b ~/sapl/policies/default.saplbundle
```

Output:

```
Bundle: default.saplbundle

Signature:
  Status: SIGNED
  Algorithm: Ed25519
  Key ID: prod-2026
  Created: 2026-02-07T14:13:24.414521581Z

Manifest:
  Configuration ID: bundle@a1b2c3d4e5f60718
  Attribution: "sapl-node/5.0.0"

Configuration (pdp.json):
  {
    "algorithm": {
      "votingMode": "PRIORITY_PERMIT",
      "defaultDecision": "DENY",
      "errorHandling": "PROPAGATE"
    },
    "variables": {}
  }

Policies:
  - permit-read.sapl (50 bytes)
```

### 7. Generate Client Credentials

Generate an API key for a client application:

```shell
sapl generate apikey \
  --id my-client --pdp-id default
```

Output:

```
API Key
=======

User ID:    my-client
PDP ID:     default
Key:        sapl_t18oOMEJp8_YN9QHFlgsbZ88lK82HyeoQbEAQU55vHV
API Key ID: t18oOMEJp8

Configuration (application.yml):
--------------------------------
io.sapl.node:
  allowApiKeyAuth: true
  users:
    - id: "my-client"
      pdpId: "default"
      apiKeyId: "t18oOMEJp8"
      apiKey: "$argon2id$v=19$m=16384,t=2,p=1$..."

Usage (curl):
-------------
curl -H 'Authorization: Bearer sapl_t18oOMEJp8_...' \
  -X POST http://localhost:8080/api/pdp/decide-once \
  -H 'Content-Type: application/json' \
  -d '{"subject":"alice","action":"read","resource":"document"}'
```

Or generate Basic Auth credentials:

```shell
sapl generate basic \
  --id my-client --pdp-id default
```

Store the plaintext credentials securely. Only the Argon2-encoded values go into the server configuration.

### 8. Configure and Start the Server

Create a `config/application.yml` next to the JAR:

```yaml
io.sapl:
  pdp.embedded:
    pdpConfigType: BUNDLES
    policiesPath: bundles
  node:
    allowNoAuth: true
    defaultPdpId: "default"

server:
  address: localhost
  port: 8080
  ssl:
    enabled: false
```

Place your `.saplbundle` file in the `bundles/` directory. The filename without extension becomes the PDP ID (e.g., `default.saplbundle` serves PDP ID `default`).

Start the server:

```shell
sapl
```

The server loads all bundles from the `bundles/` directory and watches for changes. When you replace a bundle file, the server reloads it automatically.

### APIs of the server

The server offers two APIs, both on by default:

| API | Paths | Turn off |
|-----|-------|----------|
| PDP API: the SAPL HTTP API, the OpenID Authorization API and RSocket | `/api/pdp/*`, `/access/v1/*`, RSocket port | `--no-pdp-api` or `io.sapl.node.pdpApi.enabled=false` |
| Attribute API: writes, reads, deletes, lists and counts the attribute values of the PDP ids | `/api/attributes/*` | `--no-attribute-api` or `io.sapl.node.attributeApi.enabled=false` |

The OpenID Authorization API alone is turned off with `io.sapl.node.openidAuthzApi.enabled=false`. The SAPL HTTP API and RSocket stay on.

A turned off API answers `404` and is left out of the API reference at `/scalar`. All switches are checked at runtime, so they also work in the native image. The configuration of the PDPs is loaded in any case, so a node with only the Attribute API is administered with the same bundles and extensions as one that decides:

```shell
sapl server --no-pdp-api
```

Such a node warns at start that a PDP id that uses the attribute repository instance `volatile` keeps its values in the memory of this node, where no client gets a decision from them. See [ATTRIBUTE-API.md](ATTRIBUTE-API.md) for the requests.

With `allowNoAuth`, the node warns at start for each transport bound to an address other than loopback. The warning names what clients without authentication may do there: request authorization decisions, change and read attribute values, or both, depending on the APIs that are on.

## CLI Reference

SAPL Node includes CLI tools that run without starting the server.

```
sapl [COMMAND]

Commands:
  bundle      Policy bundle operations
  generate    Generate authentication credentials
  attributes  Read, write, delete, list and count attribute values
```

Check the version:

```shell
sapl --version
```

### bundle create

Create a policy bundle from a directory containing `.sapl` files and a `pdp.json`.

```
sapl bundle create -i <dir> -o <file>

Options:
  -i, --input           Input directory containing policies
  -o, --output          Output .saplbundle file
  --configuration-id    Configuration id recorded in the bundle manifest
                        (defaults to a content-derived bundle@<hash16> id)
```

The resulting configuration id is printed on stdout on success.

### bundle sign

Sign a bundle with an Ed25519 private key. Overwrites the input bundle unless `-o` is specified.

```
sapl bundle sign -b <file> -k <key> [options]

Options:
  -b, --bundle   Bundle file to sign
  -k, --key      Ed25519 private key file (PEM, PKCS8)
  -o, --output   Output file (default: overwrites input)
  --key-id       Key identifier (default: "default")
```

### bundle verify

Verify a signed bundle against an Ed25519 public key. Exit code 0 on success, 1 on failure, 2 for an invalid command line.

```
sapl bundle verify -b <file> -k <key> [options]

Options:
  -b, --bundle          Bundle file to verify
  -k, --key             Ed25519 public key file (PEM, X.509)
  --check-expiration    Fail if signature has expired
```

### bundle inspect

Display bundle contents, signature status, configuration, and policy list.

```
sapl bundle inspect -b <file>

Options:
  -b, --bundle  Bundle file to inspect
```

### bundle keygen

Generate an Ed25519 keypair for bundle signing.

```
sapl bundle keygen -o <prefix> [options]

Options:
  -o, --output  Output prefix (creates <prefix>.pem and <prefix>.pub)
  --force       Overwrite existing files
```

### generate basic

Generate Basic Auth credentials with Argon2-encoded password.

```
sapl generate basic --id <id> --pdp-id <pdpId>

Options:
  -i, --id       Client identifier
  -p, --pdp-id   PDP ID for multi-tenant routing
```

### generate apikey

Generate an API key with its Argon2-encoded hash. Configure both `apiKeyId` and `apiKey` from the same run.

```
sapl generate apikey --id <id> --pdp-id <pdpId>

Options:
  -i, --id       Client identifier
  -p, --pdp-id   PDP ID for multi-tenant routing
```

### attributes

Read, write, delete, list and count the attribute values of a running node through its Attribute API. Every option that takes JSON must be exactly one JSON value, so a text is written in quotes.

```
sapl attributes read --attribute-repository <instance> --name <name> [--entity <json>] [--arguments <json array>]
sapl attributes write --attribute-repository <instance> --name <name> [--entity <json>] [--arguments <json array>] --value <json> [--ttl <seconds>]
sapl attributes write --attribute-repository <instance> -f <file>
sapl attributes delete --attribute-repository <instance> --name <name> [--entity <json>] [--arguments <json array>]
sapl attributes list --attribute-repository <instance> [--filter <json object>] [--limit <n>] [--offset <n>]
sapl attributes count --attribute-repository <instance> [--filter <json object>]

Options of every command:
  --url          URL of the node (defaults to SAPL_URL, else https://localhost:8443)
  --attribute-repository   Name of the attribute repository instance of the node, such as volatile. Required
  --insecure     Accept a connection without TLS and skip TLS certificate verification. Development only
  --token        Bearer token for an API key or a JWT (env: SAPL_BEARER_TOKEN)
  --basic-auth   HTTP Basic credentials as user:password (env: SAPL_BASIC_AUTH)
  --output       File for the answer of read, list and count
```

`write -f` takes a body of `/api/attributes/<instance>/write` and applies all its operations in one transaction. `-f -` reads it from stdin. A command exits with `0` on success, with `1` if a file cannot be read, the node cannot be reached, or the API rejects the request or finds no value, and with `2` if the command line is invalid. [ATTRIBUTE-API.md](ATTRIBUTE-API.md) describes the filter and every answer.

```shell
sapl attributes write --attribute-repository volatile --entity '"alice"' --name user.role --value '"admin"' --ttl 60
sapl attributes list --attribute-repository volatile --filter '{"library":"user"}'
```

## Server Configuration

SAPL Node is configured via `application.yml`. Place it in a `config/` directory next to the JAR, or pass `--spring.config.additional-location=file:/path/to/application.yml`.

### Listener Ports

| Listener | Default | Environment variable | Spring environment variable | Property |
|----------|---------|----------------------|-----------------------------|----------|
| HTTP or HTTPS | 8080 | `PORT` | `SERVER_PORT` | `server.port` |
| RSocket over TCP | 7000 | `RSOCKET_PORT` | `IO_SAPL_NODE_RSOCKET_PORT` | `io.sapl.node.rsocket.port` |

The packaged `application.yml` reads the short names. If both names are set, the Spring environment variable takes precedence.
SAPL Node runs its own RSocket server. Setting `spring.rsocket.server.port` neither changes the PDP port nor opens another listener.

### PDP Source Types

| Type | Description |
|------|-------------|
| `DIRECTORY` | Single directory with `pdp.json` and `.sapl` files. Hot-reloads on changes. |
| `MULTI_DIRECTORY` | Parent directory where each subdirectory is a tenant. Each subdirectory needs its own `pdp.json` and `.sapl` files. |
| `BUNDLES` | Watches a directory for `.saplbundle` files. Filename (minus extension) becomes the PDP ID. |

`RESOURCES` is not supported in SAPL Node (it loads from the classpath, which is for embedded use in Spring Boot applications).

```yaml
io.sapl.pdp.embedded:
  pdpConfigType: BUNDLES     # DIRECTORY, MULTI_DIRECTORY, or BUNDLES
  policiesPath: bundles       # path to the policy source directory
```

### Authentication

SAPL Node supports four authentication modes. Enable one or more in `application.yml`:

```yaml
io.sapl.node:
  allowNoAuth: false       # allow unauthenticated requests
  allowBasicAuth: true     # HTTP Basic authentication
  allowApiKeyAuth: false  # Bearer token API keys
  allowOauth2Auth: false   # OAuth2/JWT tokens
  defaultPdpId: "default"  # PDP ID for unauthenticated requests
```

**Client credentials** are defined in the `users` list. Use the `generate` CLI commands to create Argon2-encoded secrets:

```yaml
io.sapl.node:
  users:
    - id: "my-client"
      pdpId: "default"
      basic:
        username: "my-client"
        secret: "$argon2id$v=19$m=16384,t=2,p=1$..."
      apiKeyId: "<from-generator>"
      apiKey: "$argon2id$v=19$m=16384,t=2,p=1$..."
```

The `pdpId` field routes the client to a specific tenant's policies. For single-tenant deployments, use `"default"`.

**OAuth2/JWT** requires Spring Security's resource server configuration:

```yaml
io.sapl.node:
  allowOauth2Auth: true
  oauth:
    pdpIdClaim: "sapl_pdp_id"   # JWT claim for tenant routing

spring.security.oauth2:
  resourceserver:
    jwt:
      issuer-uri: https://auth.example.com/realm
```

### TLS

Use standard Spring Boot SSL properties:

```yaml
server:
  port: 8443
  ssl:
    enabled: true
    key-store: file:/path/to/keystore.p12
    key-store-password: "changeit"
    key-store-type: PKCS12
```

### Bundle Security

Bundles can be signed with Ed25519 keys. Configure verification in `bundleSecurity`:

```yaml
io.sapl.pdp.embedded.bundleSecurity:
  # Option 1: Global public key (verifies all bundles)
  publicKeyPath: "/etc/sapl/public.key"
  # or inline: public-key: "MCowBQYDK2VwAyEA..."

  # Option 2: Per-tenant key catalogue
  keys:
    prod-key: "MCowBQYDK2VwAyEA..."
    staging-key: "MCowBQYDK2VwAyEA..."
  tenants:
    production:
      - "prod-key"
    staging:
      - "staging-key"

  # Option 3: Allow unsigned bundles (development only)
  allowUnsigned: true
  unsignedTenants:
    - "development"
```

At least one option must be configured. For production, use signed bundles with key verification.

### Sealed Bundle Secrets and Recipient Rotation

The node can keep multiple X25519 recipient private keys during a publisher-driven
rotation:

```yaml
io.sapl.pdp.embedded:
  secrets:
    privateKeyPaths:
      - "/run/secrets/bundle-recipient-2026.jwk"
      - "/run/secrets/bundle-recipient-2025.jwk"
    acceptUnencrypted: false
```

Each key requires a unique `kid`. The JWE header on every sealed leaf selects the
matching key; the node does not try unrelated keys. Add the new private key and
restart the node before publishers begin resealing bundles. Keep the previous key
until every configured bundle has moved to the new recipient, then remove it and
restart again. Mount private JWK files read-only in containers.

## Observability

SAPL Node integrates with Spring Boot Actuator for health checks, info endpoints, and Prometheus metrics.

### Actuator Endpoints

The following endpoints are exposed by default:

| Endpoint | Auth Required | Description |
|----------|---------------|-------------|
| `/actuator/health` | No | Overall health status (for load balancers) |
| `/actuator/health/liveness` | No | K8s liveness probe |
| `/actuator/health/readiness` | No | K8s readiness probe |
| `/actuator/info` | Yes | PDP configuration details (configType, index, paths) |
| `/actuator/prometheus` | Yes | Prometheus metrics scrape endpoint |

Health endpoints are unauthenticated so K8s probes work without credentials. Info and Prometheus require authentication to prevent information disclosure.

Health details (per-PDP status, configuration IDs, error messages) are only shown to authenticated users (`show-details: when-authorized`).

### Kubernetes Probes

```yaml
apiVersion: apps/v1
kind: Deployment
spec:
  template:
    spec:
      containers:
        - name: sapl
          image: ghcr.io/heutelbeck/sapl-node:5.0.0-SNAPSHOT
          ports:
            - containerPort: 8080
          livenessProbe:
            httpGet:
              path: /actuator/health/liveness
              port: 8080
            initialDelaySeconds: 15
            periodSeconds: 10
          readinessProbe:
            httpGet:
              path: /actuator/health/readiness
              port: 8080
            initialDelaySeconds: 10
            periodSeconds: 5
          startupProbe:
            httpGet:
              path: /actuator/health/liveness
              port: 8080
            initialDelaySeconds: 5
            periodSeconds: 5
            failureThreshold: 12
```

The startup probe gives the PDP up to 60 seconds to compile policies before liveness checks begin.

### Prometheus Metrics

Enable metrics collection in `application.yml`:

```yaml
io.sapl.pdp.embedded:
  metricsEnabled: true
```

SAPL Node exposes four custom metrics covering the golden signals for PDP decision traffic:

| Metric | Type | Tags | Description |
|--------|------|------|-------------|
| `sapl.decisions` | Counter | `decision` (PERMIT, DENY, INDETERMINATE, NOT_APPLICABLE) | Total authorization decisions by outcome |
| `sapl.decision.first.latency` | Timer | | Time from subscription to first decision |
| `sapl.subscriptions.active` | Gauge | | Currently active SSE streaming subscriptions |
| `sapl.subscription.duration` | Timer | | Total lifetime of completed subscriptions |

These metrics cover both one-shot (`decide-once`) and streaming (`decide`) endpoints. Standard Spring Boot HTTP metrics (`http.server.requests`) are also available for request-level monitoring.

When `metricsEnabled` is `false` (the default in embedded mode), no metrics are recorded and there is zero runtime overhead.

**Example Prometheus scrape config:**

```yaml
scrape_configs:
  - job_name: sapl
    metrics_path: /actuator/prometheus
    basic_auth:
      username: prometheus
      password: secret
    static_configs:
      - targets: ['sapl:8080']
```

### Info Endpoint

The `/actuator/info` endpoint exposes PDP configuration under the `sapl` key:

```json
{
  "sapl": {
    "configType": "BUNDLES",
    "index": "NAIVE",
    "configPath": "/policies",
    "policiesPath": "bundles"
  }
}
```

## Bundle Format

A `.saplbundle` file is a ZIP archive:

```
my-policies.saplbundle
+-- .sapl-manifest.json    (manifest: configuration id, metadata, SHA-256 hashes, optional signature)
+-- pdp.json               (PDP configuration)
+-- policy1.sapl           (policy files)
+-- policy2.sapl
+-- ...
```

The PDP and the `sapl bundle` commands read up to 1000 UTF-8 files at the archive root and up to 1 GiB in total after decompression. They reject symbolic links, nested archives, inconsistent ZIP records and bundles that expand beyond 100 times their size.

The manifest carries the bundle's configuration id and attribution. When signed, it also contains an Ed25519 signature over the manifest, covering the SHA-256 hashes of all files.

## PDP Configuration (pdp.json)

```json
{
  "algorithm": {
    "votingMode": "PRIORITY_PERMIT",
    "defaultDecision": "DENY",
    "errorHandling": "PROPAGATE"
  },
  "variables": {}
}
```

Since SAPL 5.0.0, pdp.json must not contain a `configurationId` field; a pdp.json still carrying one is rejected with a migration message. The configuration id lives in the bundle manifest (set at build time or content-derived as `bundle@<hash16>`) and is derived from content for directory (`dir:<dirName>@<hash16>`) and resource (`res:<name>@<hash16>`) sources. It appears in health endpoints and decision logs, enabling operators to correlate decisions with the exact publication that produced them.

Voting modes: `PRIORITY_DENY`, `PRIORITY_PERMIT`, `UNANIMOUS`, `UNANIMOUS_STRICT`, `UNIQUE`.

Default decision: `PERMIT`, `DENY`, or `ABSTAIN`.

Error handling: `PROPAGATE` or `ABSTAIN`.

Variables defined here are available to all policies.

## Benchmarking

`sapl benchmark` measures embedded PDP throughput and latency with a built-in timing harness.

### Quick benchmark

```shell
sapl benchmark --dir ./policies -s '"alice"' -a '"read"' -r '"document"'
```

### Benchmark options

```
--warmup-iterations N       Number of warmup iterations (default: 3)
--warmup-time N             Seconds per warmup iteration (default: 45)
--measurement-iterations N  Number of measurement iterations (default: 5)
--measurement-time N        Seconds per measurement iteration (default: 45)
-t, --threads N             Concurrent benchmark threads (default: 1)
-b, --benchmark METHOD      decideOnceBlocking (default) or decideStreamFirst
--latency                   Measure latency after throughput (default: true)
--latency=false             Measure throughput only
-o, --output DIR            Output directory for benchmark results
```

To measure the first decision of a stream with four threads, run

```shell
sapl benchmark --rbac --threads 4 -b decideStreamFirst -o ./results
```

### Remote benchmarking

Use `sapl loadtest` against a running server. For example, to warm up for five seconds before measuring, run

```shell
sapl loadtest --url http://localhost:8080 --warmup-seconds 5 -s '"alice"' -a '"read"' -r '"document"'
```

Use `--warmup-seconds 0` to skip warmup or `--warmup-until-converged` to wait for throughput to stabilize.

### Generating benchmark policy corpus

A test utility generates standardized policy sets with varying counts and complexity:

```shell
mvn test-compile -pl sapl-node -q
java -cp sapl-node/target/test-classes:sapl-node/target/classes io.sapl.node.cli.BenchmarkPolicyGenerator /tmp/benchmark-policies
java -cp sapl-node/target/test-classes:sapl-node/target/classes io.sapl.node.cli.BenchmarkPolicyGenerator /tmp/benchmark-policies --large
```

The standard corpus generates: `empty`, `simple-1`, `simple-10`, `simple-100`, `simple-500`, `complex-1`, `complex-10`, `complex-100`, `all-match-100`.

The `--large` flag adds: `simple-1000`, `simple-5000`, `simple-10000`, `complex-1000`, `all-match-1000`.

All scenarios use the same subscription:

```shell
-s '{"name":"alice","roles":["admin"],"department":"engineering","clearanceLevel":5}' -a '"read"' -r '"document"'
```

### Running the full benchmark suite

Benchmark scripts are in `sapl-node/benchmarks/`. See `benchmarks/README.md` for full documentation.

```shell
cd sapl-node/benchmarks
./run-sapl4.sh "java -jar ../target/sapl-node-5.0.0-SNAPSHOT.jar" /tmp/bench-jvm
./run-sapl4.sh ../target/sapl /tmp/bench-native quick
./run-all.sh "java -jar ../target/sapl-node-5.0.0-SNAPSHOT.jar" /tmp/bench-full standard
```

Each scenario produces a results subdirectory with JSON (JMH-compatible), Markdown, and CSV files.

### Output formats

When `--output` is specified, each run produces timestamped files:

```
results/
  20260323-154207_embedded_all_1threads.json    JMH-compatible JSON
  20260323-154207_embedded_all_4threads.json
  20260323-154207_embedded_report.md            Markdown with methodology, results, latency, scaling tables
  20260323-154207_embedded_report.csv           CSV for chart generation
```
