# SAPL 5.0.0

This release adds bundle carried extensions, sealed secrets, signed realm indexes, and optional admission limits on the SAPL Node transports.

- PDP configuration bundles can carry extension data that the host runtime deploys transactionally with each configuration update. The capability is host specific and intentionally not covered in detail in the reference documentation.
- Secrets in PDP configurations can be sealed as JWE tokens (ECDH-ES on X25519 with A256GCM) and are unsealed by the PDP at configuration load, so bundles at rest never contain cleartext secrets.
- Realm indexes sign the set of bundles a consumer tracks (EdDSA JWS) and carry a monotonic sequence that rejects rollback and replay of older configurations.
- The PDP configuration and bundle sources were reworked for robustness, with hardened parsing and consistent error handling across all source types.
- SAPL Node gained optional global admission limits, caps on concurrent SSE streams, RSocket connections and streams per connection, and request rate limits on the unary endpoints. All default to unbounded, rejections fail closed with retriable errors and are observable through the `sapl.limits.rejections` metric. See the configuration reference for the `io.sapl.node.limits` properties.
- SAPL Node JWT access can now be gated by scope via `io.sapl.node.oauth.required-scopes`, complementing the audience gate, and `oauth.pdp-id-claim` accepts dot-separated paths into nested claims, validated at startup.
- The HTTP policy information point now binds credentials to destinations. A credential is a named `secrets.http.<key>` entry carrying its headers and an `allowedBaseUrls` allowlist; policies can no longer supply credential headers, and a secret is sent only to a URL matching its allowlist by scheme, host, port, and path prefix. Fail closed, no unnamed default credential.
- The `units` functions recognize unit suffixes independently of the JVM default locale.
- `time.timeBetween` resolves the unit name independently of the JVM default locale.
- `x509.hasDnsName` compares DNS names independently of the JVM default locale.
- The size limit messages of the text format functions (JSON, CSV, XML, YAML, TOML, sanitization) name the limit in ASCII digits under every JVM default locale.
- `array.range` and `array.rangeStepped` accept bounds and steps written as whole decimals such as `4.0`.
- The `bitwise` functions accept operands and positions written as whole decimals such as `4.0`.
- Error messages created with `Value.error(format, args)` and `Value.errorAt(location, format, args)` are formatted with the root locale, so numbers appear in ASCII digits under every JVM default locale.
- The `permissions` functions accept permission values written as whole decimals such as `6.00`.
- `array.sort` orders numbers by their exact value. Integers beyond 2^53 and decimals that differ past double precision no longer end up in the wrong order.
- `math.clamp` compares exact values and returns the selected number unchanged. Numbers beyond double precision are no longer rounded, and reversed bounds that are equal as doubles are rejected.
- `string.join` keeps empty elements as fields. `string.join(["", "a"], ",")` returns `",a"` instead of `"a"`.
- Breaking: `string.length`, `indexOf`, `lastIndexOf`, `substring`, `substringRange`, `leftPad`, `rightPad` and `standard.length` on text count Unicode code points instead of UTF-16 code units. Characters outside the Basic Multilingual Plane count once and are never split.
- `filter.blacken` counts the disclosed prefix and suffix and the automatic number of replacements in Unicode code points. Characters outside the Basic Multilingual Plane are masked once and never split.
- Breaking: `compilerOptions` are validated when a configuration is loaded. A configuration is rejected if it sets an unknown option, a value of the wrong type, or a number that is not a whole number in range. Limits must be at least 1, `minPoliciesForIndexing` at least 0. `CompilationContext` holds a typed `CompilerOptions` record, and its `OPTION_`, `DEFAULT_` constants and option reader methods are removed.
- An error found while folding constants at compile time reports the source location of its own expression. Two equal expressions that fail the same way no longer both report the location of the first one.
- `keys.jwkFromPublicKey` writes EC coordinates at the full field width of the curve, including leading zero bytes, as RFC 7518 requires.
- The `signature` functions accept signatures in URL-safe Base64 as documented. Before, only the standard alphabet was decoded.
- Breaking: `x509.extractCommonName` returns the CN of the most specific relative name when a subject contains several common names. Before, it returned the most general one.
- `x509.hasDnsName` no longer matches a name with an empty leftmost label such as `.example.com` against a wildcard name such as `*.example.com`.
- Breaking: `cidr.getUsableHostCount`, `getFirstUsableAddress` and `getLastUsableAddress` treat blocks of one or two addresses as fully usable. IPv4 `/31` has 2 usable hosts and `/32` has 1 instead of 0, IPv6 `/127` has 2 and `/128` has 1, and the first and last usable address stay inside the block.
- Breaking: the `cidr` functions accept only IPv4 dotted quads without leading zeros and the IPv6 text forms of RFC 4291, each with an optional decimal prefix. Empty text, single numbers, hexadecimal or binary parts, zones, masks, ranges, wildcards and surrounding whitespace are invalid. Functions return an error for them and `cidr.isValid` returns false.
- `cidr.merge` no longer loses blocks. `cidr.merge(["192.168.0.0/16", "10.0.0.0/8"])` returned only the first block, and an input with the highest address of a family failed. Results are sorted by address family with IPv4 first, then by lowest address.
- Breaking: `cidr.anonymizeIp` returns the CIDR block including its prefix, for example `192.168.1.0/24` instead of `192.168.1.0`. An input block with a shorter prefix keeps that prefix. `cidr.hashIpPrefix` hashes this block, so its results change and differ between prefix lengths.
- Breaking: `cidr.contains`, `containsMatches` and `intersects` compare across address families by mapping IPv4 into `::ffff:0:0/96`. `cidr.contains("10.0.0.0/8", "::ffff:10.0.0.5")` is true instead of false.
- Breaking: the Base64 and Base64 URL functions in `encoding` require zero unused pad bits, so `Zh==` is invalid and `Zg==` encodes `f`. Strict and lenient functions accept the empty string. Only the lenient functions accept omitted padding. The error texts for invalid Base64 changed.
- Breaking: `csv.csvToVal` rejects duplicate headers. Before, the later column silently replaced the earlier one.
- Breaking: `csv.valToCsv` rejects the export when two field names of one object become the same header after formula escaping. Before, one cell was lost.
- Breaking: `csv.valToCsv` accepts only text, numbers, booleans and null as cells. Arrays and objects are rejected, and error and undefined cells return an error instead of throwing.
- Breaking: `time.timeBetween` compares dates in UTC for `WEEKS` and larger units. Before, it used the default time zone of the host.
