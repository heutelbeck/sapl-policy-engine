---
layout: default
title: Getting Started
parent: SAPL Node
nav_order: 701
---

## Getting Started

SAPL Node is both a PDP server and a CLI tool in a single binary. Applications query it for authorization decisions via HTTP. You use the same binary on your workstation to create, sign, and inspect policy bundles and to generate client credentials. Whether you run the server directly or in Docker, you will need the binary locally for these operations.

### Getting the Binary

Download the archive for your platform from the [releases page](https://github.com/heutelbeck/sapl-policy-engine/releases).

On Linux or macOS, extract the archive:

```shell
tar xzf sapl-*-linux-amd64.tar.gz
```

On Windows, extract the `.zip` file using Explorer or any archive tool.

Each archive contains the `sapl` binary (ready to run, no runtime dependencies), the `LICENSE`, and a `README.md`. Place the binary somewhere on your `PATH` or in the directory where you plan to run the server.

Verify the installation:

```shell
./sapl --version
```

#### Installing with DEB or RPM

On Debian/Ubuntu and Red Hat/Fedora, platform packages are available from the same releases page. These install the binary to `/usr/bin/sapl` and set up the PATH automatically. See the [Getting Started guide](../1_2_GettingStarted/) for package installation commands.

#### Installing with Nix

On NixOS or with Nix, the [`sapl-nix`](https://github.com/heutelbeck/sapl-nix) flake packages the binary in a release and a snapshot channel and provides a NixOS module that runs SAPL Node as a service:

```shell
nix run github:heutelbeck/sapl-nix -- --version
```

See the [`sapl-nix` README](https://github.com/heutelbeck/sapl-nix#readme) for flake, NixOS, and Home Manager usage.

#### GitHub Actions

For CI pipelines, use the [`setup-sapl`](https://github.com/heutelbeck/setup-sapl) action to install the CLI automatically:

```yaml
steps:
  - uses: actions/checkout@v4
  - uses: heutelbeck/setup-sapl@v1
  - run: sapl test --dir ./policies
```

The action downloads the correct binary for the runner platform and adds it to the PATH. See the [Testing CI/CD Integration](../5_0_TestingSAPLPolicies/#cicd-integration) section for coverage gates and SonarQube integration examples.

### Quick Start

This walkthrough sets up a working node from scratch, deploys a policy, and queries the PDP. No configuration files are needed. The built-in defaults keep setup minimal: no TLS and policies loaded from the current directory. The node ships fail-closed and requires choosing an authentication mode before it starts. This walkthrough passes `--no-auth` to accept unauthenticated requests for local exploration.

Create a working directory and a policy file:

```shell
mkdir demo
```

Create `demo/tick.sapl`. This policy uses the built-in time PIP to grant access only when the current second is divisible by 5:

```
policy "tick"
permit
  time.secondOf(<time.now>) % 5 == 0;
```

The `<time.now>` attribute is a stream. It emits the current UTC timestamp once per second. Every time a new value arrives, the PDP re-evaluates the policy and pushes an updated decision to all connected clients.

Start the server:

```shell
cd demo && ./sapl --no-auth
```

The node starts on `localhost:8080` with no TLS. The `--no-auth` flag accepts unauthenticated requests for local exploration. Without an authentication choice the node fails closed and refuses to start. No `pdp.json` is needed. When absent, the PDP uses the default combining algorithm (`PRIORITY_DENY` with `DENY` default and `PROPAGATE` error handling).

In a separate terminal, request a one-shot decision:

<details open markdown="1">
<summary>sapl CLI</summary>

```shell
sapl decide-once --remote --insecure --url http://localhost:8080 -s '"anyone"' -a '"read"' -r '"clock"'
```

The CLI connects to `https://localhost:8443` by default, so `--url` names this node. `--insecure` accepts the connection without TLS to it. Without it the client refuses a plain `http://` URL.

</details>
<details markdown="1">
<summary>curl</summary>

```shell
curl -s http://localhost:8080/api/pdp/decide-once -H 'Content-Type: application/json' -d '{"subject":"anyone","action":"read","resource":"clock"}'
```

</details>

The response is a single JSON object. Depending on the current second, the decision is either `PERMIT` or `DENY`. With the default `DENY` combining algorithm, the seconds where the policy does not apply resolve to `DENY` rather than `NOT_APPLICABLE`.

Now try streaming. This is where SAPL shows its strength. The PDP holds the connection open and pushes a new decision every time the policy evaluation result changes:

<details open markdown="1">
<summary>sapl CLI</summary>

```shell
sapl decide --remote --insecure --url http://localhost:8080 -s '"anyone"' -a '"read"' -r '"clock"'
```

</details>
<details markdown="1">
<summary>curl</summary>

```shell
curl -N http://localhost:8080/api/pdp/decide -H 'Content-Type: application/json' -d '{"subject":"anyone","action":"read","resource":"clock"}'
```

</details>

Watch the output. Every few seconds, the decision flips between `PERMIT` and `DENY` as the current time crosses a multiple of five. The application does not need to poll. The PDP pushes changes as they happen.

Press `Ctrl+C` to stop the stream. The PDP cleans up the subscription automatically.

Try editing `tick.sapl` while the stream is running. Change `% 5` to `% 10` and save. The PDP detects the change, recompiles the policy, and pushes an updated decision on the same connection. No restart needed.

While the server is running, you can also check its operational state. The health endpoint shows whether policies loaded successfully:

```shell
curl -s http://localhost:8080/actuator/health | jq .
```

You should see `"status": "UP"` with a `pdps` detail block showing the state `LOADED`, the active combining algorithm, and the number of loaded documents. If a policy has a syntax error, the state changes to `ERROR` and the health status drops to `DOWN`.

The info endpoint shows PDP configuration. This endpoint requires authentication in production. Here it is reachable because the node was started with `--no-auth`:

```shell
curl -s http://localhost:8080/actuator/info | jq .
```

For Prometheus metrics, Kubernetes probes, and decision logging, see [Monitoring](../7_7_Monitoring/).

### Directory Layout

The minimal working directory is simply the binary and your policy files:

```
demo/
  sapl
  tick.sapl
```

For more complex setups, add a `pdp.json` to configure the combining algorithm and a `config/application.yml` to override defaults:

```
demo/
  sapl
  pdp.json          (optional)
  tick.sapl
  config/
    application.yml  (optional, overrides built-in defaults)
```

Spring Boot automatically loads `config/application.yml` on startup. The `configPath` and `policiesPath` properties default to `.` (the working directory). For bundle based deployments, the working directory holds `.saplbundle` files instead of raw `.sapl` files. See [Policy Sources](../7_3_PolicySources/) for the different source types and [Configuration](../7_2_Configuration/) for the full property reference.

### Installing with DEB or RPM

Download the package for your distribution from the [releases page](https://github.com/heutelbeck/sapl-policy-engine/releases).

```shell
sudo dpkg -i sapl_5.0.0-SNAPSHOT_amd64.deb
```

Or for RPM-based distributions:

```shell
sudo rpm -i sapl-5.0.0-SNAPSHOT.x86_64.rpm
```

#### What the Package Installs

The package creates a `sapl` system user (no shell, no login) and installs the following files:

```
/usr/bin/sapl                                  binary
/usr/share/man/man1/sapl*.1                    man pages
/usr/share/bash-completion/completions/sapl    tab completion
/usr/lib/systemd/system/sapl.service           systemd unit
/etc/sapl/application.yml                      configuration
/var/lib/sapl/                                 data directory (sapl:sapl, 0750)
/var/lib/sapl/README                           quickstart guide
/var/lib/sapl/example/                         example policies and pdp.json
```

The configuration file at `/etc/sapl/application.yml` is preserved on package upgrades. The service unit explicitly loads this file with `--spring.config.location=file:/etc/sapl/application.yml`, which replaces the JAR-embedded defaults entirely.

The service is configured in `BUNDLES` mode with signature verification enabled. The node will not start serving decisions until bundle security is configured.

#### Deploying Your First Bundle

Use the included example policies to create a signed bundle:

```shell
sudo sapl bundle keygen -o /etc/sapl/signing
sudo sapl bundle create -i /var/lib/sapl/example -o /var/lib/sapl/default.saplbundle -k /etc/sapl/signing.pem
```

Configure the public key in `/etc/sapl/application.yml`:

```yaml
io.sapl.pdp.embedded:
  bundleSecurity:
    publicKeyPath: /etc/sapl/signing.pub
```

#### Managing the Service

Start the service and enable it on boot:

```shell
sudo systemctl enable --now sapl
```

Other common operations:

```shell
sudo systemctl stop sapl
sudo systemctl restart sapl
systemctl status sapl
```

#### Inspecting Logs

The service logs to the journal. View logs with `journalctl`:

```shell
journalctl -u sapl -f
journalctl -u sapl --since today
journalctl -u sapl -p err
```

Enable evaluation diagnostics by setting `printTextReport: true` in `/etc/sapl/application.yml` and restarting the service. See [Monitoring](../7_7_Monitoring/) for all diagnostic options.

#### Verifying

```shell
curl -s http://localhost:8080/actuator/health | jq .
```

You should see `"status": "UP"`. The PDP watches `/var/lib/sapl/` for bundle changes and reloads automatically.

Replace the example policies with your own by creating `.sapl` files in a directory and rebuilding the bundle. See `/var/lib/sapl/README` for the full workflow.

#### Service Hardening

The systemd unit runs with strict security restrictions: `NoNewPrivileges`, `ProtectSystem=strict`, `ProtectHome=true`, and write access limited to `/var/lib/sapl/`. The service cannot write outside its data directory. Place signing keys and TLS keystores in `/etc/sapl/` (readable but not writable by the service).

### Running with Docker

For container deployments, the server runs inside Docker while you use the local `sapl` binary for CLI operations like bundle creation and credential generation.

The container image is `ghcr.io/heutelbeck/sapl-node`. Released versions use the version tag (e.g., `ghcr.io/heutelbeck/sapl-node:5.0.0-SNAPSHOT`). The examples below use the current development tag `5.0.0-SNAPSHOT`. This is the original JVM image. It is the best default for sustained throughput, low tail latency, and deployments that load extension jars at runtime.

SAPL Node also publishes minimal native images. The `ghcr.io/heutelbeck/sapl-node:<version>-min` tag is a multi architecture manifest for amd64 and arm64. Use `ghcr.io/heutelbeck/sapl-node:<version>-min-amd64` to pin x86_64 deployments. Use `ghcr.io/heutelbeck/sapl-node:<version>-min-arm64` to pin ARM64 deployments.

The minimal images package the native binary on a distroless base. They are smaller, have less attack surface, and boot faster than the JVM image. The tradeoff is a lower performance ceiling under sustained load because there is no JIT, no ZGC, and no runtime loadable extension jars. All Docker images default to `BUNDLES` mode with signature verification enabled. The node will not start until bundle security is configured.

To get started with signed bundles:

```shell
mkdir policies
echo '{"algorithm":{"votingMode":"PRIORITY_DENY","defaultDecision":"DENY","errorHandling":"PROPAGATE"}}' > policies/pdp.json
echo 'policy "allow-all" permit' > policies/allow-all.sapl
sapl bundle keygen -o signing
sapl bundle create -i ./policies -o ./bundles/default.saplbundle -k signing.pem
```

Run the container, mounting the bundles directory and the public key:

```shell
docker run -p 8443:8443 -v ./bundles:/pdp/data:ro -v ./signing.pub:/pdp/signing.pub:ro -e SERVER_ADDRESS=0.0.0.0 -e IO_SAPL_PDP_EMBEDDED_BUNDLESECURITY_PUBLICKEYPATH=/pdp/signing.pub ghcr.io/heutelbeck/sapl-node:5.0.0-SNAPSHOT
```

For development or evaluation without signing, disable signature verification:

```shell
docker run -p 8443:8443 -v ./bundles:/pdp/data:ro -e SERVER_ADDRESS=0.0.0.0 -e IO_SAPL_PDP_EMBEDDED_BUNDLESECURITY_ALLOWUNSIGNED=true ghcr.io/heutelbeck/sapl-node:5.0.0-SNAPSHOT
```

To use raw `.sapl` files instead of bundles (for learning or demos), override the policy source type:

```shell
docker run -p 8443:8443 -v ./policies:/pdp/data:ro -e SERVER_ADDRESS=0.0.0.0 -e IO_SAPL_PDP_EMBEDDED_PDPCONFIGTYPE=DIRECTORY ghcr.io/heutelbeck/sapl-node:5.0.0-SNAPSHOT
```

The `SERVER_ADDRESS=0.0.0.0` override is required so Docker's port mapping can reach the server. The default `127.0.0.1` only accepts connections from within the container.

Environment variables follow Spring Boot's naming convention: dots become underscores, camelCase becomes uppercase. For example, `io.sapl.node.allowBasicAuth` becomes `IO_SAPL_NODE_ALLOWBASICAUTH`. See [Configuration](../7_2_Configuration/) for all available properties.

You can also mount a full `application.yml` instead of using individual environment variables:

```shell
docker run -p 8443:8443 -v ./config:/pdp/config:ro -v ./bundles:/pdp/data:ro -e SERVER_ADDRESS=0.0.0.0 ghcr.io/heutelbeck/sapl-node:5.0.0-SNAPSHOT
```

### CLI Reference

The `sapl` binary doubles as a CLI tool. The CLI commands (`decide`, `decide-once`, `check`, `test`) do not use Spring Boot configuration. They resolve policies through command-line options or automatic discovery from `~/.sapl/`.

#### Policy Discovery

When no `--dir` or `--bundle` flag is given, CLI commands look for policies in `~/.sapl/`:

- If `.sapl` files are found, the CLI uses `DIRECTORY` mode.
- If `.saplbundle` files are found, the CLI uses `BUNDLES` mode and auto-discovers `~/.sapl/public-key.pem` for signature verification.
- If both `.sapl` and `.saplbundle` files are present, the CLI exits with an error (ambiguous source).
- Use `--no-verify` to skip bundle signature verification during development.

```
~/.sapl/
  pdp.json              optional PDP configuration
  *.sapl                policy files (DIRECTORY mode)
  *.saplbundle          bundle files (BUNDLES mode)
  public-key.pem        optional signing key for bundle verification
```

For local evaluation, `--secrets-key` selects sealed subscription secrets. Every scalar value must unseal with that key. Without the flag, the CLI passes subscription secrets through unchanged, including `ENC[...]` tokens.

#### Remote Mode

All evaluation commands accept `--remote` to connect to a running SAPL Node instead of evaluating locally. By default, the connection uses HTTP/JSON (`--json`). Add `--rsocket` to use the RSocket transport instead, which provides higher throughput and lower latency for high-volume workloads. With `--rsocket` the payloads are in the SAPL binary format, and the client falls back to protobuf for a server that does not speak it. `--binary` selects RSocket with the SAPL binary format only, without the fallback, and `--protobuf` selects RSocket with protobuf only. The four options exclude each other.

**HTTP (default):**

| Flag | Environment Variable | Default |
|------|---------------------|---------|
| `--url` | `SAPL_URL` | `https://localhost:8443` |
| `--token` | `SAPL_BEARER_TOKEN` | |
| `--basic-auth` | `SAPL_BASIC_AUTH` | |

**RSocket (`--rsocket`, `--binary` or `--protobuf`):**

| Flag | Default |
|------|---------|
| `--host` | `localhost` |
| `--port` | `7000` |
| `--rsocket-tls` / `--no-rsocket-tls` | on |

`--host`, `--port`, `--rsocket-tls` and `--no-rsocket-tls` require one of the three RSocket options. `--url` cannot be combined with them.

**Transport security and secrets (both transports):**

| Flag | Effect |
|------|--------|
| `--insecure` | Accepts a connection without TLS and skips TLS certificate verification. Development only. |
| `--seal-to` | JWK file with the X25519 public key of the node. Seals the secrets of the subscription to it before they are sent. |
| `--use-plaintext-subscription-secrets` | Sends all subscription secrets unchanged. Cannot be combined with `--seal-to`. |

A connection without TLS (an `http://` URL, or RSocket with `--no-rsocket-tls`) is refused by default, with or without credentials, since subscriptions, decisions and credentials can be read and decisions forged on the network. The default URL `https://localhost:8443` uses TLS. A node without TLS, such as the node on `localhost:8080` out of the box, needs `--insecure` and its `http://` URL given with `--url`. RSocket uses TLS on the same port by default. The RSocket endpoint of a local node without TLS needs `--rsocket --no-rsocket-tls --insecure`. Use `--insecure` to accept that risk during development. A refused connection names the flags that resolve it.

If a subscription contains secrets in `--secrets` or the file supplied with `-f`, choose exactly one of the two flags. Without either flag, the command refuses to send the subscription. Giving both flags fails the argument check even for a subscription without secrets.

With `--seal-to`, the CLI seals every scalar value, including text that already looks like an `ENC[...]` token. With `--use-plaintext-subscription-secrets`, configure the node with `io.sapl.node.usePlaintextSubscriptionSecrets=true` so it passes all values to policy information points unchanged. A proxy or load balancer that terminates TLS can read and log plaintext secrets. Without TLS everyone on the network path can read them.

Flags take precedence over environment variables. For evaluation command details (`decide`, `decide-once`, `check`), see [Getting Started](../1_2_GettingStarted/). For `test`, see [Testing SAPL Policies](../5_0_TestingSAPLPolicies/).

#### Bundle and Credential Commands

The following commands run locally without starting the server. Use them to manage bundles and generate credentials for your `application.yml`.

| Command | Description |
|---------|-------------|
| `sapl bundle create` | Create a `.saplbundle` archive from a directory of `.sapl` files and a `pdp.json`. Optionally signs in the same step. |
| `sapl bundle sign` | Sign a bundle with an Ed25519 private key. |
| `sapl bundle verify` | Verify a signed bundle against a public key. |
| `sapl bundle inspect` | Display bundle contents, signature status, and policy list. |
| `sapl bundle keygen` | Generate an Ed25519 keypair for bundle signing. |
| `sapl generate basic` | Generate Basic Auth credentials and a ready-to-paste YAML block. |
| `sapl generate apikey` | Generate an API key and a ready-to-paste YAML block. |

Run any command with `--help` for the full option reference. See also the [CLI Reference](../7_9_CommandLine/) for the complete man page documentation.

For authentication and TLS setup, see [Security](../7_6_Security/). For health checks and metrics, see [Monitoring](../7_7_Monitoring/).
