---
layout: default
title: PDP Configuration
parent: The SAPL Policy Language
nav_order: 102
---


## PDP Configuration

The PDP evaluates policies against authorization subscriptions. Its runtime behavior is governed by a configuration which is loaded alongside policy documents. This configuration is independent of any specific deployment model and defines what the PDP needs regardless of how it is deployed.

### Combining Algorithm

The combining algorithm determines how votes from multiple matching policies resolve into a single authorization decision. When no algorithm is configured, the PDP uses a default of `PRIORITY_DENY` with `DENY` default decision and `PROPAGATE` error handling. This default is deliberately restrictive: it denies by default and propagates errors so that misconfigurations fail visibly rather than silently granting access.

For a detailed explanation of each algorithm and guidance on choosing one, see [Combining Algorithms](../2_5_CombiningAlgorithms/).

### Variables

Variables are optional key-value pairs available to all policies during evaluation. They are constant-folded into the constants stratum at compilation time (see [Evaluation Semantics](../2_11_EvaluationSemantics/#the-three-strata)), making them as cheap to evaluate as literal values.

Common uses include:

- **Feature flags and tenant identifiers**: Values that policies need but that do not belong in the authorization subscription.
- **Attribute finder option defaults** (`attributeFinderOptions`): Global defaults for stream behavior such as timeouts, retries, and polling intervals. See [The Attribute Broker](../2_8_FunctionsAndAttributes/#the-attribute-broker) for the full option reference.

Variables are not to be confused with the `environment` field of the authorization subscription. The `environment` carries request-scoped context sent by the PEP, while variables are operator-configured constants shared across all evaluations.

A policy reads a variable by its name. A name that is no plain identifier, or that is a keyword, is written in backticks, for example `` `first name` ``. A PDP configuration with a variable of the empty name or of the name `subject`, `action`, `resource`, `environment`, `@` or `#` is refused, because no policy could read such a variable.

### Secrets

Secrets are optional PDP-level credentials available to PIPs during evaluation. They complement subscription-level secrets (see [Authorization Subscriptions](../2_1_AuthorizationSubscriptions/#secrets)) and are the right choice for infrastructure credentials shared across all evaluations, such as database connection strings or API keys for external services.

PDP-level secrets are configured once and automatically available to all PIPs via the `AttributeAccessContext`.

Secrets never live inside `pdp.json`. They are carried in a dedicated file next to it, and the file name states whether the content is sealed:

- **`secrets.json`**: cleartext secrets, for development setups only.
- **`secrets.sealed.json`**: sealed secrets. Every scalar leaf is replaced by an `ENC[...]` token encrypted to an X25519 recipient key, while the structure and key names stay readable. The recipient (the PDP, or the cluster sharing the key) restores the values at load time.

```json
{
  "externalApiKey": "ENC[eyJhbGciOiJFQ0RILUVTIi...]"
}
```

A directory or bundle never mixes cleartext and sealed secrets files. Either every secrets file is sealed or none is. A `pdp.json` containing an inline `secrets` section is rejected with an error pointing to the dedicated file. Use `sapl bundle seal` to seal a policy directory and `sapl bundle keygen-secrets` to generate the recipient keypair (see [SAPL Node](../7_0_SaplNode/)).

### The `pdp.json` Format

In SAPL Node and bundle-based deployments, the PDP configuration is stored as a `pdp.json` file alongside policy documents:

```json
{
  "requiredEngineVersion": ">=5.0.0 <6.0.0",
  "requiredExtensions": ["upstreams"],
  "attributeRepository": "kundea",
  "algorithm": {
    "votingMode": "PRIORITY_DENY",
    "defaultDecision": "DENY",
    "errorHandling": "ABSTAIN"
  },
  "compilerOptions": {
    "indexing": "AUTO",
    "unrollInOperator": false,
    "minPoliciesForIndexing": 10,
    "maxIndexNodes": 500000
  },
  "variables": {
    "tenantId": "acme-corp",
    "featureFlags": {
      "experimentalPipEnabled": false
    },
    "attributeFinderOptions": {
      "initialTimeOutMs": 5000,
      "retries": 3
    }
  }
}
```

The `algorithm` object is optional. When absent, the PDP uses the default combining algorithm (`PRIORITY_DENY`, `DENY`, `PROPAGATE`). The `variables` section is also optional. Secrets are not part of `pdp.json` (see [Secrets](#secrets) above). Unknown fields in `pdp.json` are rejected so misspelled requirements cannot be silently ignored.

The configuration id identifies a publication in health endpoints and decision logs. Since SAPL 5.0.0, a `configurationId` field in `pdp.json` causes the loader to reject the configuration. A bundle records its id in `.sapl-manifest.json`. An explicit manifest id takes precedence. Otherwise the derived id is `bundle@<hash16>` for a bundle, `dir:<dirName>@<hash16>` for a directory, `res:<name>@<hash16>` for classpath resources and `embedded@<hash16>` for embedded policies.

Identical relative file names and contents give the same hash across sources. The engine hashes each file as read, including plaintext secrets or sealed secrets before unsealing. Embedded configurations use the same `pdp.json` format as bundles, with policies sorted by source text and named `document-00000.sapl`, `document-00001.sapl` and so on. Extensions and secrets use the same file names as in a policy directory.

To reproduce `<hash16>`, sort the file names by UTF-16 code unit. For each file, feed its relative name and then its manifest hash (`sha256:` followed by the standard padded Base64 encoding of its SHA-256 digest) into SHA-256. Encode both strings in UTF-8 and prefix each with its byte count as an eight-byte big-endian integer. Take the first 16 lowercase hexadecimal digits of the resulting digest.

#### Required Engine Version

<span id="requiredEngineVersion"></span>`requiredEngineVersion`: optional NPM style semantic version range that the running `sapl-pdp` version must satisfy before the configuration is accepted. Omitting the field or setting it to `null` skips this check. Blank strings, malformed ranges and values of other JSON types are rejected.

The engine version comes from the build metadata packaged with `sapl-pdp`, including prerelease identifiers such as `SNAPSHOT`. It is independent of the API serialization identifier. A declared requirement is rejected when the engine version is unavailable, invalid or outside the required range. The error identifies the PDP, the rejected configuration, the running version and the requirement.

Prerelease versions must be explicitly included for their major, minor and patch version. The range `*` accepts release versions but excludes prerelease versions and still requires a valid engine version.

`SaplBuildInfo.minimumVersionRequirement()` generates a requirement accepted by the installed engine. A release such as `5.0.0` produces `>=5.0.0`, while `5.0.0-SNAPSHOT` produces `>=5.0.0-0`. Build metadata is omitted. The generated range excludes prereleases of later base versions such as `5.1.0-SNAPSHOT`. An unavailable or invalid build version causes an `IllegalStateException`. SAPL Server EE uses this method as the default for new configurations and imports without a requirement. Existing explicit requirements are preserved.

| Engine version | Requirement | Accepted |
|:---------------|:------------|:---------|
| `5.0.0` | `>=5.0.0 <6.0.0` | Yes |
| `4.1.0` | `>=5.0.0 <6.0.0` | No |
| `5.0.0-SNAPSHOT` | `>=5.0.0 <6.0.0` | No |
| `5.0.0-SNAPSHOT` | `>=5.0.0-0 <6.0.0` | Yes |
| `5.0.0-SNAPSHOT` | `5.0.0-SNAPSHOT` | Yes |

A rejected update leaves the last working configuration active with status `STALE`. Without a working configuration, the status is `ERROR`. Rejection happens before extension processing and compilation. Existing authorization subscriptions stay open and can adopt a later compatible configuration. A rejected configuration is not retained for later plugin updates.

#### Required Extensions

<span id="requiredExtensions"></span>`requiredExtensions`: optional array of extension names the recipient must support and successfully prepare before accepting the configuration. Omitting the field or providing an empty array declares no required extensions. Null values, other JSON types and array entries that are not strings are rejected.

Each listed name must have configuration in `ext-<name>.json`, secrets in `ext-<name>-secrets.sealed.json` or both. For the example above, provide `ext-upstreams.json` or the matching secrets file alongside `pdp.json`. The same declaration applies to policy directories and bundles. Extension secrets follow the sealing rules described in [Secrets](#secrets).

A recipient may ignore unsupported extensions that are not listed. SAPL Node and the embedded PDP ignore such an extension and log a warning that names the extension and the PDP id. A recipient rejects the whole configuration if a required extension is unsupported or cannot be prepared. A rejected update leaves the last working configuration active with status `STALE`. Without a working configuration, the status is `ERROR`. The declaration in `pdp.json` is covered by the bundle signature.

The Java configuration exposes these names through `PDPConfiguration.requiredExtensions()`. JSON serialization of the complete configuration uses the same `requiredExtensions` field. `BundleBuilder.withRequiredExtension(name)` adds a name to the declaration in `pdp.json` and retains names already declared there.

#### Attribute Repository

<span id="attributeRepository"></span>`attributeRepository`: optional name of the attribute repository instance whose attribute values the policies of the PDP id read. Omitting the field or setting it to `null` uses the instance the host names as default. Other JSON types are rejected.

SAPL Node defines its instances in `io.sapl.pdp.embedded.attributeRepositories` (see [SAPL Node Configuration](../7_2_Configuration/#attribute-repositories)). A configuration that names an unknown or disabled instance, or an instance that does not allow the PDP id, is rejected with a message that names the PDP id and the instance. A rejected update leaves the last working configuration active with status `STALE`. Without a working configuration, the status is `ERROR`. An embedded PDP of the SAPL Spring Boot starter reads the same properties. A PDP built with `PolicyDecisionPointBuilder`, such as the one of `sapl decide-once` for local policies, has the one instance `volatile` unless it is given others. It accepts a configuration that names `volatile` and rejects one that names another instance in the same way.

#### Compiler Options

The `compilerOptions` object and all its fields are optional. Omitted fields use the defaults listed below. A configuration is rejected if it sets an option that is not listed, a value of the wrong type, or a number that is not a whole number in the valid range. Limits must be at least `1`, `minPoliciesForIndexing` at least `0`, and no number may exceed `2147483647`.

* <span id="indexing"></span>`indexing`: policy index strategy: `AUTO` (heuristic selection), `NAIVE` (linear scan), `CANONICAL` (count-and-eliminate algorithm), or `SMTDD` (semantic multi-terminal decision diagram with constant comparison groups). Default: `AUTO`. In AUTO mode, the PDP selects NAIVE for small policy sets and attempts SMTDD for larger ones, falling back to CANONICAL if the diagram exceeds the node limit.
* <span id="unrollInOperator"></span>`unrollInOperator`: when `true`, transforms `EXPR in [a, b, c]` into equality chains for improved index matching. Default: `false`.
* <span id="minPoliciesForIndexing"></span>`minPoliciesForIndexing`: minimum policy count before `AUTO` mode considers advanced indexing. Below this threshold, NAIVE is used. Default: `10`.
* <span id="maxIndexNodes"></span>`maxIndexNodes`: maximum number of diagram nodes of all kinds that the construction of the SMTDD index creates. The count includes the nodes of intermediate results. An index that is built never has more nodes than the limit. An index can be refused although the finished diagram would have had fewer. If exceeded, AUTO falls back to CANONICAL. Default: `500000`.
* <span id="maxIndexDepth"></span>`maxIndexDepth`: maximum depth of the SMTDD index. The depth is the largest number of evaluations one decision needs in the diagram: one for each constant comparison group and one for each other predicate on the way. It is computed before the diagram is merged, as an upper bound. An index that is built is never deeper than the limit. An index can be refused although the finished diagram would have been shallower. Building the diagram takes stack for every level. If exceeded, AUTO falls back to CANONICAL, and an explicit SMTDD falls back to NAIVE. At most `2000`. Default: `1000`.
* <span id="maxDnfClauses"></span>`maxDnfClauses`: maximum number of disjunctive normal form (DNF) clauses per policy applicability expression for the canonical index. Exceeding the limit falls back to the naive index. Default: `10000`.
* <span id="regexMaxPatternBytes"></span>`regexMaxPatternBytes`: maximum length of a regular expression in UTF-8 bytes, for the `=~` operator and the patterns of enforced schemas. Default: `1024`.
* <span id="regexNestLimit"></span>`regexNestLimit`: maximum nesting of the groups, classes and repetitions of a regular expression, for the `=~` operator and the patterns of enforced schemas. At most `256`. Default: `64`.
* <span id="regexSizeLimitKilobytes"></span>`regexSizeLimitKilobytes`: maximum size of a compiled regular expression in kilobytes of 1024 bytes, for the `=~` operator and the patterns of enforced schemas. A larger limit admits larger patterns, such as bounded repetitions of Unicode classes, at the price of compile time and of native memory: each pattern may hold up to about twice its compiled size per thread that matches it. Default: `256`. Maximum: `1048576`.
* <span id="regexDfaSizeLimitKilobytes"></span>`regexDfaSizeLimitKilobytes`: maximum size in kilobytes of 1024 bytes of the cache of the lazy DFA of a search, for the `=~` operator and the patterns of enforced schemas. It bounds memory and speed and never changes a result. At most `1048576`. Default: `2048`.
* <span id="regexMaxTextBytes"></span>`regexMaxTextBytes`: maximum length in UTF-8 bytes of a text that the `=~` operator or a pattern of an enforced schema is matched against. The time of a match grows with the length of the text. Default: `65536`.
* <span id="lowLatencyMode"></span>`lowLatencyMode`: when `true`, the compiler emits eager operator variants that subscribe all children in parallel for the lowest end-to-end decision latency, at the cost of subscribing to children whose values may turn out to be unneeded. When `false`, operators emit lazy variants that short-circuit on the first incomplete or error child, minimizing the per-pass subscription set. The observable decision is identical in both modes. Default: `true`.
* <span id="maxPolicyDocuments"></span>`maxPolicyDocuments`: maximum number of `*.sapl` documents loaded from a directory source. Loading stops once this cap is reached. Default: `10000`.
* <span id="maxTotalSizeMegabytes"></span>`maxTotalSizeMegabytes`: maximum combined size of `*.sapl` documents loaded from a directory, in megabytes of 1048576 bytes. Exceeding the limit rejects the configuration. Default: `1024`.

### Configuration Updates

The engine processes configuration changes in order. Each activation publishes the voter and its status before notifying listeners, then completes the extension commit before another change can run. Existing authorization subscriptions stay open and receive later configurations in order.

A configuration or plugin change requested from a listener or an extension callback is queued. Returning from that nested call confirms that the change was queued. It does not mean the change is already active. A status query inside the same callback still observes the current transition. Calls from outside the callbacks wait until their requested change has finished.

The same ordering applies to configuration removal, expiration, source errors and closing the configuration source. An initial subscription callback also defers changes until it returns. After the source closes, further updates are ignored.

Plugin updates migrate one PDP at a time. Waiting configuration changes can run between individual migrations. An ordinary plugin update call returns after its migrations finish. Each caller executes its own changes on its own thread under the source lock. Only nested changes from the same thread are queued. The queue does not create a background worker or transfer work between threads.

A failed configuration update retains the last working voter only when that voter belongs to the current plugin bundle. Otherwise the PDP serves an error voter with status `ERROR`, so a retired plugin bundle cannot remain active after migration.

An unexpected activation failure records `STALE` when a working voter from the current plugin bundle remains available, or `ERROR` otherwise. A direct load reports the original exception to its caller. The candidate remains available for a retry on a later plugin update. A successful retry activates its policies and deploys the matching extensions.

Configuration changes and new subscriptions ignored after the source closes produce a warning identifying the operation and PDP. Repeated closing and unsubscribing after close are silent, idempotent cleanup operations. Listener failures and extension lifecycle failures identify the operation, configuration when available, exception type and original cause in the log. Extension runtime failures remain the host's responsibility and do not change the PDP configuration status.

Fatal errors abort the current batch and are rethrown. The log identifies queued changes discarded by the abort. Update listeners must avoid requesting another update unconditionally for every notification, since that feedback keeps the requesting thread busy until the listener stops generating updates.

For deployment details, see [SAPL Node](../7_0_SaplNode/). For the bundle structure that packages `pdp.json` with policy documents, see [Bundle Wire Protocol](../7_5_BundleWireProtocol/).
