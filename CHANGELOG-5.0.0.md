# SAPL 5.0.0

## New

- Attribute values of a PDP id can live in PostgreSQL, MongoDB or Redis, also a Redis Cluster. SAPL Node builds its attribute repository instances at start from `io.sapl.pdp.embedded.attributeRepositories`, also several of one type, and shares each among the PDP ids that use it. The field `attributeRepository` of `pdp.json` names the instance of a PDP id. Without it the instance named by `default` applies, at first `volatile`, which keeps the values in memory. A configuration that names an unknown or disabled instance, or one whose `pdpIds` do not allow the PDP id, is rejected, and the last configuration stays active. An embedded PDP of the Spring Boot starter reads the same settings and has the instance `volatile` without them.
- The Attribute API of SAPL Node writes, reads, deletes, lists and counts the attribute values of the PDP id of the client in the attribute repository instance the path names, at `/api/attributes/<instance>/<operation>`. A client whose PDP id may not use the instance, or that names none the node has, gets `404` with the type `https://sapl.io/problems/no-attribute-repository`. It is on by default, `sapl server --no-attribute-api` turns it off. `io.sapl.node.attributeApi.maxRequestBodyBytes` limits its request bodies, by default to 1 MiB.
- `sapl attributes read`, `write`, `delete`, `list` and `count` call the Attribute API. `--attribute-repository` names the instance.
- An attribute value is not written to an address whose entity or arguments hold the character U+0000, which PostgreSQL cannot store. The Attribute API refuses such a write with `400`.
- An attribute repository instance takes a value of at most 1 MiB by default, counted in bytes of UTF-8 as the database stores it. Its `maxValueBytes` sets another limit, up to what the database holds. A larger value is rejected as too large, and the Attribute API answers `413` with a detail that names the limit in bytes.
- An attribute repository instance connects to its database with TLS and verifies the certificate and the host name, with the trust store of the JVM. Only `allowInsecureTransport: true` connects in clear text, and the node warns at start.
- SAPL Node and an application with the SAPL Spring Boot starter do not start with invalid settings of their attribute repository instances and name the instance and the setting, never a value. A placeholder that cannot be resolved, a blank required setting, a duration without a unit and an environment variable that starts with `IO_SAPL_PDP_EMBEDDED_ATTRIBUTE_REPOSITORIES_` instead of `IO_SAPL_PDP_EMBEDDED_ATTRIBUTEREPOSITORIES_` are such settings. A database that cannot be reached does not stop the start.
- SAPL Node and the embedded PDP log a warning for an extension of a configuration that they do not support and that is not required, naming the extension and the PDP id.
- `sapl server --no-pdp-api` turns off the PDP APIs, so a node only administers attribute values.
- Secrets in PDP configurations can be sealed as JWE tokens and are unsealed when the configuration loads.
- Use `sapl secrets seal` to seal the secrets of an authorization subscription for SAPL Node.
- For local evaluation, `sapl decide`, `decide-once` and `check` use `--secrets-key` to unseal policy and subscription secrets. With this flag every subscription secret must be sealed. Without it the commands pass subscription secrets through unchanged.
- The Java HTTP and RSocket clients seal every subscription secret with `sealSecretsWith(key)`, the remote CLI with `--seal-to` and the Spring Boot starter with `io.sapl.pdp.remote.seal-to`. To send values unchanged, use `usePlaintextSubscriptionSecrets()`, `--use-plaintext-subscription-secrets` or `io.sapl.pdp.remote.use-plaintext-subscription-secrets=true`. Configuring both modes fails when building the client, checking CLI arguments or starting the application. With neither mode selected, requests with secrets fail before anything is sent.
- Signed realm indexes protect the bundles a consumer tracks against rollback and replay.
- Bundles can carry extension data that is deployed with each configuration.
- The SAPL binary format (`application/vnd.sapl.binary`) for RSocket and in `SaplBinaryCodec`, specified in the documentation.
- The RSocket client keeps a pool of connections: `connections(int)`, `io.sapl.pdp.remote.connections` and `io.sapl.pdp.remote.format`.
- The Java remote PDP client sends `sapl-pdp-client-java/<version>` as its `User-Agent` on HTTP decision and OAuth2 token requests. A custom `User-Agent` on the supplied HTTP client takes precedence.
- The Spring Boot starter trusts the certificate of a remote PDP through a Spring SSL bundle, `io.sapl.pdp.remote.ssl-bundle`, on both transports.
- The retry backoff and the timeout of a remote PDP can be set on both transports: `backoff(Duration, Duration)` and `timeout(Duration)` on the RSocket client, and `io.sapl.pdp.remote.first-backoff`, `max-backoff` and `timeout` in the Spring Boot starter.
- SAPL Node can limit SSE streams, RSocket connections and streams, and request rates (`io.sapl.node.limits`, metric `sapl.limits.rejections`). All are unbounded by default.
- SAPL Node can require token scopes (`io.sapl.node.oauth.requiredScopes`). `oauth.pdpIdClaim` takes a path into nested claims.
- A function declared with `@Function(acceptsErrors = true)` receives errors as arguments. `standard.onErrorMap`, `reflect.isError`, `reflect.isDefined` and `reflect.typeOf` do.
- Compiler options for the limits of regular expressions: `regexMaxPatternBytes`, `regexNestLimit`, `regexSizeLimitKilobytes`, `regexDfaSizeLimitKilobytes` and `regexMaxTextBytes`.
- Compiler option `maxIndexDepth` for the largest number of evaluations that one decision needs in the SMTDD policy index. Default `1000`, at most `2000`. A configuration beyond the limit is indexed with the next strategy, as beyond `maxIndexNodes`.
- `<jwt.token>.scopeArray` holds the scopes of a token as an array.
- The operator can limit the destinations of the HTTP PIP with `allowedBaseUrls` in the variable `http` of the PDP configuration. If the list is set, a request or WebSocket to a URL outside its prefixes is an error and nothing is sent. Without the list every destination can be requested, as before.
- `geo.gmlToGeoJSON` reads GML 2 and 3, `geo.isEmpty` tells an empty geometry, and `geo.wktToGeoJSON` and `geo.gmlToGeoJSON` take `swapAxes`.
- A string can stand in single quotes as well, such as `'a string'`, in policies and in the test language. `\'` writes a single quote inside a string.
- `TestConfiguration.Builder.withCoverageFileWriteDisabled` turns off the coverage file that the test fixture writes for each scenario to `target/sapl-coverage/coverage.ndjson`, for a caller of `PlainTestAdapter` that writes the coverage of the results itself.
- The template of a subtemplate can start with a prefix operator, such as `flags :: !@` or `values :: -@`. Before, it had to stand in parentheses.

## Breaking changes

### Policies and evaluation

- Realm and bundle signatures require Ed25519. Trust bindings must refer to existing catalogue keys and signed content must identify the bound key.
- An extension cannot supply both cleartext and sealed secrets.
- Duplicate JSON keys in `pdp.json` and overlapping file names for embedded extension settings and secrets are rejected.
- Configuration ids for directories, classpath resources and embedded policies change once. The same files now give the same hash across all sources. Bundle ids stay unchanged.
- Regular expressions follow the syntax of the Rust `regex` crate and match in linear time, in `=~`, `patterns`, JSON Schema, the content filter and the test language. Look-around, backreferences, atomic groups, possessive quantifiers and `\Q..\E` are gone. `\d`, `\w`, `\s`, `\b` and `(?i)` follow Unicode.
- A text searched by a regular expression is limited to 64 KiB, a pattern to 1024 bytes. A text that cannot be searched is an error, never a non-match.
- The engine needs the native library of rustregex4j, for now for Linux x86_64 with glibc or musl.
- `!!x` is an error if `x` is no Boolean.
- The head operator `|<...>` is removed. A policy that uses it is a syntax error. Every attribute finder subscribes to its attribute. A value that must stay the same for a whole authorization subscription, such as the time the authorization started, is supplied by the PEP in the subscription, for example in `environment`.
- The obligation `relational:queryRewriting` is no longer handled. It was a second name of `sql:queryRewriting`. Write `sql:queryRewriting` in the policy.
- Brackets nest at most 32 deep, expressions at most 256 deep.
- An attribute without a first value within `initialTimeOut` is an error, no longer `undefined`.
- A PIP connection stays open for `gracePeriodMs` (default 2000) after its last reader.
- The HTTP PIP sends credentials only from named `secrets.http.<key>` entries and only to their `allowedBaseUrls`. Policies can no longer set credential headers.
- The HTTP PIP refuses the header `Transfer-Encoding`, `urlParameters` that are no object of texts, numbers and Booleans, and an object or array as the `body` of a WebSocket request. A binary WebSocket message is an error value instead of being dropped. A request names `SAPL/<version>` as its `User-Agent` unless `headers` sets one.
- The Traccar PIP takes as entity only the identifier of a device or geofence, a whole number greater than zero in decimal digits. Before, an entity such as an empty text or `0` returned the data of other devices and geofences.
- The Traccar PIP sends a token in the header `Authorization: Bearer`, no longer in the URL. Credentials directly under `secrets.traccar` count only for the default server, and a `baseUrl` with a query or a fragment is refused.
- The HTTP PIP reads the entry that `secretsKey` names only from the secrets of the PDP. An entry of the subscription secrets is named with the new `subscriptionSecretsKey`. A header that both entries set is an error.
- The settings of the PIPs have uniform names, and the old names are no longer read. Traccar: the variable `traccar` instead of `TRACCAR_CONFIG`, `allowInsecureTransport` instead of `allowInsecureHttp`, `username` instead of `userName`. MQTT: `servers`, `defaultServerName`, `host`, `port`, `defaultResponseTimeoutMillis` and `maxPayloadBytes` instead of `brokerConfig`, `defaultBrokerConfigName`, `brokerAddress`, `brokerPort`, `defaultResponseTimeout` and `maxPayloadSize`. JWT: `url` and `allowInsecureTransport` in `publicKeyServer` instead of `uri` and `allowInsecureHttp`.
- The MQTT PIP verifies the certificate of an MQTT broker against the trust store of the JVM. The settings `tlsTrustStore` and `tlsTrustStorePassword` are gone. An MQTT broker whose certificate a private authority issued is trusted by adding the authority to the trust store of the JVM.
- `clientId` of the MQTT PIP is the prefix of the client identifier. Every connection adds a random part, so several PDPs with the same configuration can connect to one MQTT broker. Rules of an MQTT broker that name the whole client identifier must name the prefix.
- `username` and `password` directly under `secrets.mqtt` count only for the default server. A server that a policy selects by another name needs `secrets.mqtt.<name>`.
- A stream of `<mqtt.messages>` whose topic filter begins with `#` or `+` no longer gets messages of topics that begin with `$`, such as `$SYS/...`.
- A stream of `<mqtt.messages>` ends with an error when the MQTT broker refuses its subscription or does not acknowledge it in time. A `maxPayloadBytes` that is not positive is refused.
- `<jwt.token>` tells a token `EXPIRED` from the instant of `exp` on and counts the fraction of a second of `nbf`, `exp` and `iat`.
- `<jwt.token>` tells a token `MALFORMED` whose parts are not base64url without padding, or whose header or payload the JSON reader of the engine refuses, such as a duplicate member or a number outside the value model.
- `<jwt.token>` tells a token `MALFORMED` whose header parameter `jku` or `x5u` is no absolute URI, or whose `jwk` is no public RSA, EC or OKP key.
- `<jwt.token>` trusts no signature of an RSA key below 2048 bits and no token with `b64` set to `false`.
- A key id with an entry in the `whitelist` of `jwt` is pinned to that entry. The key server is not asked for it.
- `<jwt.token>` tells a token `UNTRUSTED` instead of an error when the URL of the key server cannot be requested, and never asks the key server for the key ids `.` and `..`.
- `compilerOptions` are checked when a configuration loads. An unknown option or an invalid value rejects the configuration.
- A function library or PIP whose name is a keyword, such as `all` or `in`, is refused.
- A name in backticks holds any characters, also blanks, with the escape sequences of a string and `` \` `` for a backtick, for example `` subject.`first name` ``. After a dot stands a name: `subject."first name"` is no longer accepted, write `` subject.`first name` `` or `subject["first name"]`. Inside brackets stands a string: `` subject[`key`] `` is no longer accepted, write `subject["key"]`.
- A string, and a name in backticks, ends on the line on which it starts. Write a line break inside it as `\n`.
- The messages that refuse the expression after `for` of a policy set call it the for-expression, such as `The for-expression statically evaluates to an error: ...`. Before, they said target expression.
- A string or a name in backticks with an escape for one half of a surrogate pair, such as `"\uD83D"`, or for a bidirectional control character, such as `"\u202E"`, is refused.
- An index, a bound of a slice or a step of a slice that is no integer of 32 bit, such as `subject[2147483648]` or `subject[1.5]`, and an attribute finder step in the target of a filter statement are reported with line and column when the document is parsed, also in the editor.
- A policy or policy set that defines a variable named `subject`, `action`, `resource`, `environment`, `@` or `#` is refused, also when the name is written in backticks.
- A PDP configuration with a variable of the empty name or of the name `subject`, `action`, `resource`, `environment`, `@` or `#` is refused. No policy could read such a variable.
- A slice with a step of `0`, such as `[::0]`, selects no elements and is an empty array, as in JSONPath. Before, it was an error.
- An expression step `[(...)]` or a condition step `[?(...)]` whose expression reads an attribute, such as `subject.roles[(<user.position>)]`, is refused when the policy is loaded. Before, the policy was loaded and the step was an error when it was evaluated.
- A subtemplate whose template reads an attribute, such as `subject.roles :: <user.position>`, is refused when the policy is loaded. Before, the policy was loaded and the subtemplate was an error when it was evaluated.
- A call of a function that is not loaded, or with a number of arguments that no loaded function of the name takes, such as `standard.length(1, 2)`, is refused when the policy is loaded. Before, the policy was loaded and the call was an error when it was evaluated.
- Every part of an expression is checked when the policy is loaded, also behind a part that is already known to be an error, such as the second element of `[1 / 0, subject =~ "("]`. Before, an invalid regular expression or a call of a function that is not loaded was not noticed there.
- A constant regular expression of `=~` that is not a text, such as `subject =~ 5`, is refused when the policy is loaded. Before, the policy was loaded and the expression was an error when evaluated.
- A function call with arguments that read attributes has no result until every one of these attributes has a value. Before, an error in another argument was the result at once.
- In a subtemplate applied to a value that is neither an array nor an object, `#` is `undefined`. Before, it was `0`.
- In the arguments of the function of a filter statement whose target has selection steps, `#` is the index or key of the part the function is applied to. `[10, 20] |- { @[*] : filter.replace(#) }` is `[0, 1]`. Before, `#` was `undefined` there.
- A fully qualified name of a function or attribute has at most 255 characters. A policy with a longer name does not compile, and the Attribute API refuses it with `400`.
- A policy set without an `errors` clause propagates its errors. Before, it abstained. Write `errors abstain` to keep the old behaviour.
- Every schema of a document, enforced, only for the editors or of a variable definition, is a schema of the SAPL profile of JSON Schema 2020-12, as for the `jsonschema` functions, and a document with a schema outside the profile is refused when it is loaded. A reference `sapl:variable:name` names the schema that the PDP variable `name` holds. The PDP variable `schemas` and references by `$id` are gone. `$id` and `$ref` are URI references of RFC 3986, as JSON Schema 2020-12 requires: a character outside ASCII is written as the percent escapes of its UTF-8 bytes, as in `#/$defs/caf%C3%A9`, and a port with letters, brackets in a fragment and IPv6 zone identifiers are refused. A text longer than the text limit of the compiler options that a pattern would search is an error of the validation. A field name longer than the text limit is no longer an error, as no keyword of the profile searches field names.

  To migrate a schema:

  1. Leave out `$schema` or name `https://json-schema.org/draft/2020-12/schema`.
  2. Give every schema object with keywords of one kind of value the matching `type`, such as `"type": "string"` next to `minLength`.
  3. Replace a keyword outside the profile by a condition of the policy, and objects of several shapes by a union with a tag field.
  4. Move each schema of the PDP variable `schemas` into a PDP variable of its own and reference it as `sapl:variable:name` instead of by its `$id`.
  5. Write a character outside ASCII in `$id` and `$ref` as the percent escapes of its UTF-8 bytes.

  The chapter Schemas of the SAPL documentation describes the profile in full.
- The SAPL editors propose the paths of a schema of the SAPL profile of JSON Schema 2020-12 only, with the paths of the fields that a reference, `allOf` or a union adds. A reference `sapl:variable:name` names the schema that the PDP variable `name` holds. Before, the editors read any schema and found referenced schemas by their `$id` in the PDP variable `schemas`. The schemas of the Traccar attributes name the dialect 2020-12.

### Numbers and JSON

- Numbers are exact. The value model holds at most 1000 digits with a scale of at most 1000. A JSON document with a number beyond is rejected as a whole, an arithmetic result beyond is an error.
- Equal numbers have one form. `1E2` and `100.0` are `100`, and `"n=" + 2.50` is `"n=2.5"`.
- A JSON object with a member twice is rejected wherever SAPL reads JSON, at the APIs of the node, in configurations and in `json.jsonToVal`.
- Protobuf and the SAPL binary format reject an object with a key twice, and protobuf rejects a value with two fields or another field given twice that is not a list.
- JSON strings and member names with an unpaired surrogate are rejected. This includes repository and required extension names in `pdp.json`.
- Values nest at most 500 deep in every format.
- `Value.ofJson`, `ValueJsonMarshaller.json` and `ValueJsonMarshaller.fromJsonNode` return one error value for a whole document. `NumberValue` refuses a number outside the value model.

### Functions

- The `graphql` function library was rewritten from the GraphQL specification. `graphql.isExecutable(query)` checks syntax. `graphql.validateQuery(query, schema)` checks the schema and every operation. Both return a Boolean.
- `graphql.analyzeQuery(query)`, `graphql.analyzeQuery(query, schema)`, `graphql.parseSchema(schema)`, `graphql.analyzeOperation` and `graphql.complexity` return objects with `isValid` and an `errors` array. Check `isValid` before using any other fields. For a validation report, replace `validateQuery` with the two-argument `analyzeQuery`.
- `analyzeQuery` covers every operation, including documents with both queries and mutations, and counts each use of a fragment. Read `operations`, `selections`, `paths`, `directives` and top-level metrics such as `aliasCount`. The old `valid`, `operation`, `security`, `complexity` and raw `ast` fields are gone. `parseSchema` reports roots, types, directive definitions and applications.
- `graphql.analyzeOperation(query, operationName, variables, schema)` validates the document, selects one operation, coerces variables, applies `@skip` and `@include` and merges fields by response key. It reports the selected fields and their cost with unit weights.
- `graphql.complexity(query, schema, weights)` replaces the two-argument call and the depth score. Each field contributes its weight (default 1) times the sizes of all enclosing lists. List sizes come from `first`, `last`, `limit` or `take`. Both cost reports return `nodes` and `bounded` on success. An unknown list size gives `bounded: false` and `nodes: null`. Require `bounded` before comparing `nodes`.
- `string` functions, `standard.length` and `filter.blacken` count Unicode code points.
- `permissions.all()` and `permissions.none()` are `allPermissions()` and `noPermissions()`.
- `patterns.replaceAll` uses the replacement syntax of the regex crate, and `patterns.split` keeps empty parts.
- `cidr` accepts only standard address forms. `/31`, `/32`, `/127` and `/128` are fully usable, `anonymizeIp` keeps the prefix, IPv4 matches IPv6 as `::ffff:0:0/96`, and `isPublicRoutable` follows the IANA registries.
- Base64 in `encoding` needs zero pad bits. Only the lenient functions accept missing padding.
- `csv` rejects duplicate headers and non-scalar cells, writes CRLF, skips empty lines, also before the header, and keeps names as written. `csv.valToCsv` quotes a field only where CSV requires it or where it begins or ends with white space.
- `yaml.yamlToVal` reads YAML 1.2 Core and exactly one document. `.inf`, `.nan` and unknown tags are errors.
- `yaml.valToYaml` writes block YAML without a document start marker, with every text in double quotes.
- `toml` refuses `inf`, `nan` and integers beyond 64 bits. `valToToml` takes objects only.
- `xml.valToXml` writes objects only, under the fixed element `root`, and refuses names that are no element names. An array is written as repeated elements, `null` as an empty element, and an array in an array is an error.
- Timestamps in `time` and `x509.isValidAt` need seconds and an offset. `time.timeBetween` counts weeks and longer in UTC.
- The `time` functions and the `<time.*>` attributes refuse the time zone names under `SystemV/`, which the IANA time zone database no longer holds.
- `time.localIso`, `time.localDin` and a blank zone in `time.dateTimeAtZone`, `time.timeInZone` and `time.toZone` mean UTC instead of the time zone of the host. The short zone names of Java, such as `EST` and `PST`, are no time zones.
- `time.durationFromISO` takes one minus sign in front of the whole duration and no sign inside it, and weeks only alone, as in `P2W`. `time.durationToISOCompact` writes a negative duration the same way, as `-PT1.5S`.
- `semver` follows SemVer 2.0.0 and the range grammar of node-semver. `isPreRelease` is true only with pre-release identifiers, and `isStable` needs a major version above zero. An invalid range is an error in `satisfies`, `maxSatisfying` and `minSatisfying`, as is an entry of the array that is no version. Major, minor and patch go up to 9007199254740991. `requiredEngineVersion` in `pdp.json` reads its range the same way.
- `x509.extractCommonName` returns the most specific CN.
- `x509` refuses a certificate whose validity has fractional seconds, and the Base64 of a PEM text where the Base64 of a certificate is expected.
- `x509.matchesFingerprint` takes the expected fingerprint with or without colons. `x509.hasDnsName` matches no name with a final dot. `x509.extractSubjectAltNames` writes an IPv6 address in the compressed form of RFC 5952.
- EC keys must use P-256, P-384 or P-521.
- `keys.jwkFromPublicKey` and `keys.publicKeyFromJwk` convert Ed448 keys as well.
- `signature.isValidEd25519` refuses a public key that is no canonical point of prime order, and a signature that cannot be one is `false` instead of an error. The RSA functions of `signature` verify only with a key of 2048 to 16384 bits.
- In glob classes an escaped hyphen, `&` and `~` are literals.
- The transitive closures of `graph` list the nodes in the order of the keys of the graph, followed by the nodes that are only named as neighbours in the order of their first mention. `graph.reachable_paths` is renamed to `graph.reachablePaths`.
- `geo` works in WGS 84 with the longitude first and in two dimensions. Invalid and empty geometries are errors, nothing is repaired, and the work of a call is limited. `geoDistance`, `isSimple`, `gml2ToGeoJSON` and `gml3ToGeoJSON` are removed.
- `jsonschema` checks values against the SAPL profile of JSON Schema 2020-12. `isCompliant(value, schema)` and `validate(value, schema)` take an object of variable schemas as an optional third argument, which a schema references as `sapl:variable:name`. `isCompliantWithExternalSchemas` and `validateWithExternalSchemas` are gone. The vocabulary is closed: other drafts, `not`, `if`, `then`, `else`, `contains`, `uniqueItems`, `patternProperties`, `propertyNames`, `dependentRequired`, `dependentSchemas`, `unevaluatedProperties`, `unevaluatedItems`, anchors, dynamic references and unknown keywords are refused. A keyword of one kind of value needs the matching `type`, the members of a type array, `anyOf` or `oneOf` allow disjoint kinds of values or objects with different tag values, and every recursion enters a field or an element. `format` asserts and names one of `date-time`, `date`, `time`, `uuid`, `ipv4` and `ipv6`. A schema outside the profile is an error of the call, whatever the value, and so is a value nested deeper than 256 levels. `validate` reports `valid`, `truncated` and errors with `valuePointer`, `schemaPointer` and `reason`, and for an error in a variable schema `variable` and `referencePointer`.
- `sapl.info()` reports `gitCommitTime`, the time of the commit the engine was built from, instead of `gitBuildTime`, which reproducible builds fix at 1980-02-01.
- `mqtt.isMatchingAllTopics` and `mqtt.isMatchingAtLeastOneTopic` follow MQTT 5.0 section 4.7.2: a topic filter that begins with `#` or `+` no longer matches a topic that begins with `$`, such as `$SYS/broker/load`. A policy that covers such topics names their first level, as in `$SYS/#`.

### SAPL Node, CLI and transports

- `sapl` exits with `1` for an error and `2` for an invalid command line. Results start at `3`. `check` exits with `3` for DENY, `4` for NOT_APPLICABLE, `5` for INDETERMINATE or a PERMIT with constraints and `6` for SUSPEND. `test` exits with `3` for failed tests and `4` for a missed quality gate.
- The RSocket client sends the SAPL binary format and falls back to protobuf. The node refuses an unknown data MIME type. The CLI selects a format with `--rsocket`, `--json`, `--protobuf` or `--binary`.
- Protobuf carries secrets as `ObjectValue`, so a 4.x client that sends secrets is not understood. Invalid UTF-8 and secrets that are no object are rejected.
- The OpenID Authorization API answers `400` for an attribute the value model does not admit.
- The `configurationId` of a bundle manifest must be a string.
- The Docker image of SAPL Node has no Spring Cloud Bindings.
- The FlatBuffers codec is removed.
- The RSocket settings of SAPL Node are `io.sapl.node.rsocket.*` instead of `sapl.pdp.rsocket.*`, and the environment variables `IO_SAPL_NODE_RSOCKET_*` instead of `SAPL_PDP_RSOCKET_*`.
- SAPL Node no longer contains bucket4j, and a `bucket4j` block in its configuration has no effect. Requests are limited with `io.sapl.node.limits`.
- The Document Hit Ratio replaces the Policy Hit Ratio and the Policy Set Hit Ratio. It counts every loaded document once, policy or policy set, and a document is hit when it returned its own effect at least once. A policy inside a set counts through its outcome in the Policy Coverage Ratio. `sapl test --document-hit-ratio` replaces `--policy-hit-ratio` and `--policy-set-hit-ratio`, the parameter `documentHitRatio` of the Maven plugin replaces `policyHitRatio` and `policySetHitRatio`, and the HTML report shows the Document Hit Ratio. The Maven plugin fails the build when `policyHitRatio` or `policySetHitRatio` is still set, so that a coverage gate is not dropped unnoticed.
- Coverage has eight metrics: the Document Hit Ratio, the Overall Coverage Ratio over all enforced schemas, conditions, for-expressions, policies and policy sets, one coverage ratio for each of these kinds (Schema, Condition, For-Expression, Policy and Policy Set Coverage Ratio) and the Branch Coverage Ratio over all branches. Each of them has a threshold in `sapl test` and in the Maven plugin, and the HTML report shows all of them. The Overall Coverage Ratio replaces the Condition Hit Ratio, with `--overall-coverage-ratio` instead of `--condition-hit-ratio` and `overallCoverageRatio` instead of `policyConditionHitRatio`. The Branch Coverage Ratio, with `--branch-coverage-ratio` and `branchCoverageRatio`, counts the branches of every coverage item, also the decisions of policies and policy sets, instead of true and false of conditions only. The Maven plugin fails the build when a replaced parameter is still set. A metric with nothing to count is 100. `coverage.ndjson` holds every metric under the name of its Maven parameter, and for each document its `overallCoverageRatio` and `branchCoverageRatio` instead of `branchCoveragePercent`, `conditionCount` and `fullyCoveredConditions`.
- `sapl --version` shows the commit time in a `Commit:` line instead of the build time in a `Built:` line.
- By default SAPL Node refuses a subscription if any secret is in clear text, damaged or sealed for an unknown key. HTTP returns `400` and RSocket returns `REJECTED`. With `io.sapl.node.usePlaintextSubscriptionSecrets=true`, the node passes all values to policy information points unchanged, including `ENC[...]` tokens. Empty secrets work in either mode.
- The HTTP and RSocket clients of a remote PDP refuse a connection without TLS, also one without credentials, unless `allowInsecureTransport()`, `--insecure` or `io.sapl.pdp.remote.allow-insecure-transport` is set. The default URL of `sapl decide`, `decide-once` and `check` with `--remote` is now `https://localhost:8443`. A remote PDP without TLS needs `--insecure` and its `http://` URL given with `--url`. Over RSocket they use TLS by default, and a connection without TLS needs `--no-rsocket-tls` and `--insecure`. A Unix domain socket needs no TLS.
- `sapl attributes` connects to `https://localhost:8443` by default instead of `http://localhost:8080`. It refuses a URL without TLS unless `--insecure` is given, which also skips the verification of the TLS certificate.
- SAPL Node answers every error with a problem detail of RFC 9457 as `application/problem+json` instead of plain text or a generic error body, also an unknown path, a method a path does not take and a failed authentication. Status codes and the `WWW-Authenticate` challenge stay as they were, and a `405` names the allowed methods in an `Allow` header. The OpenID Authorization API answers as before. The `404` of an address without a value in the Attribute API has the type `https://sapl.io/problems/no-attribute-value`, and `sapl attributes` prints the `detail`.
- A SAPL Node that accepts only API keys answers a request without credentials with `401` and `WWW-Authenticate: Bearer` instead of `403`, also on the OpenID Authorization API. A request with an unknown API key gets the answer of a request without credentials on every node that accepts API keys, with its challenge in `WWW-Authenticate`. A `401` of a SAPL Node names every kind of credentials the node accepts, HTTP Basic first, then `Bearer`, also on the SAPL HTTP API under `/api/pdp`, which sent no challenge before. A request with `X-Requested-With: XMLHttpRequest` is still not asked for HTTP Basic, but now gets the problem detail of every other `401`.
- A SAPL Node that accepts OAuth2 tells a client why it refuses a bearer token. The challenge in `WWW-Authenticate` carries `error="invalid_token"` and the reason, also for a token without the claim of the PDP id, and also on the SAPL HTTP API under `/api/pdp`.
- A SAPL Node with `io.sapl.node.oauth.allowJwtWithoutExpiry=true` warns once at start that it accepts tokens that never expire, instead of with every such token over RSocket and the SAPL HTTP API.
- The default TLS settings of SAPL Node offer only AES-256-GCM and ChaCha20-Poly1305 with ECDHE. AES-128, CBC, DHE and DSS cipher suites and SHA-224 signatures are gone. RSocket offers the same as HTTPS unless its SSL bundle sets options. The node rejects renegotiation started by a client and prefers the post-quantum key exchange `X25519MLKEM768`. The Docker image is based on Ubuntu 24.04.
- The setting that permits a connection without TLS is named `allowInsecureTransport` everywhere. `io.sapl.pdp.remote.allow-insecure-transport` replaces `allow-insecure-http`, `remoteBundles.allowInsecureTransport` replaces `allowInsecureHttp`, and the old names are no longer read.
- An id or a name that holds nothing but white space is refused, also when the white space is a space that does not break a line (U+00A0, U+2007, U+202F) or the next line character (U+0085). This applies to the ids of the subscriptions of a multi-subscription, to the names of attribute repository instances, to the configuration id and to the ids of mocks in tests. Before, an id or a name of only such characters was accepted.

### Java API

- A PDP configuration no longer advertises support for Java object serialization.

- On the HTTP PDP client, `setBackoffMillis(first, max)` replaces `setFirstBackoffMillis` and `setMaxBackOffMillis`. Both delays must be between 1 and 2147483647 ms. The first delay must not exceed the maximum. The Spring Boot starter now accepts a first delay above 60 s when the configured maximum allows it.
- The Spring Boot starter needs Spring Boot 4.2. An application on Spring Boot 4.1 has to move to 4.2 with SAPL 5.0.
- The Spring Boot starter now defaults to RSocket with TLS over TCP and plaintext over Unix domain sockets. For an HTTP or HTTPS URL, set `io.sapl.pdp.remote.type=http`. Plaintext RSocket over TCP requires both `io.sapl.pdp.remote.tls=false` and `io.sapl.pdp.remote.allow-insecure-transport=true`.
- A Spring Boot application has to import `sapl-bom`, and before `spring-boot-dependencies` if it imports that as a BOM. The BOM manages the TOML and CSV data formats of Jackson in the versions SAPL needs. The core of Jackson stays the one Spring Boot manages.
- `BlockingPolicyDecisionPoint` is `MultiplexingBlockingPolicyDecisionPoint`.
- `ProtobufRemoteReactivePolicyDecisionPoint` is `RSocketRemotePolicyDecisionPoint`, and the bean `protobufRSocketServer` is `rsocketPdpServer`.
- For decision interceptors, `TracedDecision.readSnapshot` is `readAttributeBindings` and `AttributeSnapshot` is `AttributeBinding`.
- The module `sapl-api-proto` is `sapl-api-codecs`.
- `Matchers.textMatching` and `text with regex` match the whole text.
- `Secrets` prints the names of the secrets with every value as `REDACTED`, instead of `SECRETS REDACTED` or `NO SECRETS`.
- The coverage of a document is held per coverage item. `CoverageItemHits` replaces `BranchHit`: it carries the kind of the item (`CoverageItemKind`), its position, its branches and how often it gave each `CoverageResult`. `PolicyCoverageData` records with `registerItem` and `recordHit` and returns the items with `getItemHits` instead of `getBranchHits`. `recordConditionHit`, `recordForExpressionHit`, `recordPolicyOutcome`, `recordPolicySetOutcome`, the `register...Branch` methods, `wasForExpressionMatched`, `wasForExpressionEvaluated`, `getPartiallyCoveredConditionCount` and `getCoveredLines` are removed. `LineCoverageInfo` holds the items of its line and is created with `of` instead of `withBranches`.
- The component `charPositionInLine` of the `ValidationError` of a SAPL document is `column` and counts from 1.
- `AggregatedCoverageData.ratio` and `TestCoverageRecord.ratio` calculate a `CoverageMetric` and replace `getPolicyHitRatio`, `getPolicySetHitRatio`, `getConditionHitRatio` and `getOverallBranchCoverage`. The counts of standalone policies and of policy sets are removed. `PolicyCoverageData.getConditionCount`, `getFullyCoveredConditionCount` and `getBranchCoveragePercent` are removed, and `getBranchLineCoverage` is `getLinesWithCoverageItems`. `HtmlLineCoverageReportGenerator.generateHtmlReport` takes the documents and calculates the metrics itself.
- The component `charPositionInLine` of the `ValidationError` of a test definition is `column` and counts from 1. A syntax error of a test definition names its column counted from 1, like its line.
- A database extension of the attribute repository names in `AttributeRepositoryProvider.mostValueBytes()` the most bytes of a value its database holds.
- A PIP with a method annotated with both `@Attribute` and `@EnvironmentAttribute` is refused. Such a method was only ever an environment attribute. Declare one method for the attribute and one for the environment attribute.
- A function library with functions of one name that a call could not tell apart is refused: two functions with the same number of parameters before any variable arguments, and two functions that both take variable arguments. Before, the library was loaded and such a call was an error.

## Fixes and improvements

- When a configuration subscriber fails, the warning now includes the PDP id, event kind and failure message without logging the configuration.
- The PDP and `sapl bundle` accept ZIP and ZIP64 bundles with up to 1000 files, 1 GiB uncompressed and a compression ratio of at most 100:1 based on the actual archive length. Both reject invalid archives, unsafe names, symbolic links, invalid UTF-8 and mixed plaintext and sealed secrets before loading, displaying or extracting files.
- `sapl loadtest --warmup-seconds` runs for the requested duration on HTTP and RSocket. `--warmup-until-converged` selects the adaptive warmup. Reports show the selected warmup.
- `sapl benchmark` rejects unknown methods. Its multithreaded example uses `--threads`, and `--latency` enables latency measurement. Use `--latency=false` to skip it.
- `sapl benchmark` verifies bundles with the selected public key unless `--no-verify` is given.
- When the RSocket port is set to zero, the startup banner shows the port assigned by the operating system.
- `/api/pdp/decide-once` returns HTTP 400 for a JSON `null` body.
- `sapl check`, `decide-once` and `decide` reject a JSON `null` subscription from a file or standard input with a clear error instead of an internal failure.
- `sapl test` rejects `NaN` as a coverage threshold.
- Attribute commands report malformed Basic credentials with a single error prefix.
- Local decisions write requested traces and reports to standard error, including in quiet mode.
- `sapl generate basic` and `apikey` preserve user and PDP IDs in the generated YAML. The API key instructions explain that the server requires both `apiKeyId` and `apiKey`.
- The short and long forms of `--quiet` and `--verbose` select the same command, including `server`.
- `sapl attributes` without an operation prints usage on standard error and exits with code 2.
- Bundle publishing checks the PDP secrets object, document limits, entry count, size and compression ratio before writing.
- Remote bundle sources log only URL origins, ignore child URLs with credentials and reject base URLs with a query, fragment or unusable port. Realm indexes and bundles keep separate ETags.
- A malformed realm index or one with missing, invalid or duplicate PDP ids leaves existing bindings and the accepted sequence unchanged. Signing rejects headers over 20,000 UTF-16 code units.
- Invalid manifests and incomplete recipient headers produce configuration errors without exposing parser input.
- Directory sources stop cleanly even during the first delivery. Temporary listing failures keep the last configuration active. A missing directory causes one removal, and a returning directory or tenant loads again once.
- Closing a configuration source releases listeners even if registration is still in progress.
- Policy documents follow relative file names in UTF-16 order unless the caller supplies an explicit order. Directory provenance retains every file name for identical policies.
- Configuration errors use the same digits and decimal point in every locale.
- Each PDP configuration keeps an immutable copy of its policy documents. Changes to the original list cannot alter a delivered configuration.

- Setting `io.sapl.pdp.remote.enabled=true` in the Spring starter now turns the embedded PDP off. Before, the embedded PDP stayed active and the remote PDP was silently not used unless `io.sapl.pdp.embedded.enabled=false` was set as well.
- A failed token request no longer reports the identity provider response as a rejection by the PDP.
- The remote clients reject subscription secrets beyond the value nesting limit before sealing or connecting.
- When a reader falls behind on a decision stream, the Java RSocket client now slows the PDP server down instead of buffering decisions without bound.
- The RSocket pool repairs a closed connection on the next request even when another connection is equally busy.
- An RSocket connection attempt stops when its last waiting caller cancels.
- Replacing an RSocket connection lets other requests on the old connection finish.
- Remote decisions must identify a requested subscription with a string ID.
- Remote group streams wait for all initial members before granting access and reject missing or extra bundle members.
- A failed OAuth grant can no longer supply a bearer token, even when its response contains one.
- The HTTP and RSocket clients refuse plaintext token endpoints unless explicitly allowed and warn on opt-in.
- The HTTP client requests short-lived credentials once per decision.
- Concurrent requests on a client share a single token refresh.
- A disconnected HTTP decision stream discards an unfinished event.
- The remote HTTP client strips one leading UTF-8 byte order mark from a decision stream and returns `INDETERMINATE` for a JSON `null` event.
- The HTTP client accepts streaming decisions only with the text/event-stream media type.
- Malformed UTF-8 in a decision event fails closed instead of changing the resource.
- The HTTP client limits each complete event to 256 KiB including comments and framing.
- The HTTP client rejects invalid or non-ASCII bearer headers before connecting, including relayed tokens.
- The HTTP client encodes subscriptions before requesting credentials or opening a connection.
- HTTP trace logs no longer contain the subject, action, resource or other subscription data.
- The HTTP client rejects duplicate JSON keys inside unknown fields of a decision.
- The RSocket client rejects keepalive times outside 1 to 2147483647 milliseconds and lifetimes shorter than the interval.
- An empty streaming group returns one indeterminate decision locally and completes without reconnecting.
- Every subscriber to a remote decision stream gets its own retry budget and backoff.
- The HTTP client rejects redirects and all other unsuccessful responses even when the response contains a permit.
- The HTTP client reports failed authentication as soon as the response headers arrive, even if the body stalls.
- The MQTT PIP shares a connection only between streams whose settings and credentials for the MQTT broker are all equal, and unsubscribes a topic filter with its last stream.
- An MQTT user name or password that MQTT cannot carry gives an error that no longer repeats the user name.
- A PIP connection survives a change of the PDP configuration if the attribute is unchanged.
- A slow decision holds up only itself, and a failed evaluation recovers with the next attribute values.
- A PIP that cannot be attached or throws an `Error` gives an error value. A cyclic attribute dependency is an error, also with `fresh`.
- A subtemplate leaves out a result that is `undefined`, as an array does. Before, the array held the undefined value and a decision with it could not be written as JSON.
- With the compiler option `unrollInOperator`, `in` over an array with an element that is an error is an error, as without the option. Before, the result could be `true` or `false`.
- `decideOnce` follows a change of the configuration while it waits for an attribute.
- Numbers stay exact in PIP responses, `pdp.json`, the OpenID Authorization API, GraphQL and the playground.
- Functions, messages, the node and the CLI no longer depend on the locale of the JVM.
- The read timeout of the HTTP PIP bounds the whole answer to a request with its body, the response headers of server-sent events and the WebSocket handshake. Its error values tell the kind of a failure and no longer show header values, whole URLs or texts of internal exceptions. The HTTP client of the default PIPs connects within 10 seconds, as documented.
- `<time.localTimeIsAfter>`, `<time.localTimeIsBefore>`, `<time.localTimeIsBetween>`, `<time.weekdayIn>`, `<time.dayOfWeekBetween>`, `<time.monthIn>` and `<time.monthBetween>` tell what holds at the time the clock shows, also after the clock was set, in an hour that the clocks of a time zone skip or repeat and on a day that a time zone leaves out or begins twice. `localTimeIsBefore` no longer stays `true` after a checkpoint in a skipped hour. They tell a value once per change and read the names of days and months independently of the locale of the JVM.
- `<time.nowIsAfter>`, `<time.nowIsBefore>` and `<time.nowIsBetween>` opened exactly at the time they name tell the value of that time, for which the named time counts as reached. Before, they told the value of the time before it until the change set for that time had run.
- `<x509.isCurrentlyValid>` and `<x509.isExpired>` tell a certificate valid at its notAfter and expired at the first instant after it.
- Corrected functions: `array.sort`, `array.range`, `math.clamp`, `string.join`, `bitwise`, `permissions`, `cidr.merge`, `keys.jwkFromPublicKey`, `signature`, `x509.hasDnsName`, `xml.xmlToVal`, `time.durationFromISO` and `geo.geodesicDistance`.
- The schemas of `<traccar.server>`, `<traccar.device>`, `<traccar.devices>` and `<traccar.traccarPosition>` allow `null` for the members that Traccar answers as `null`. One trailing slash of the `baseUrl` of a Traccar server is ignored.
- A slice with a negative step and a start or end outside the array selects as in Python: `[10::-2]` of ten elements begins at the last element, and `[:-11:-1]` reaches the first. A step near the largest index no longer wraps around. The slices in filters follow the same rules.
- An error of a function carries the location of the call.
- A document with bidirectional control characters is refused with an error at each of them that names the character, its line and its column, instead of one error without a position. A bundle names every document that holds such a character.
- A syntax error or validation error of a document names its column counted from 1, like its line. Before, most of them counted the column from 0.
- Syntax errors in SAPL and SAPLtest documents name the mistake in plain words and how to fix it, in the compiler, the test runner and the language server, as `Missing ';'. Terminate this statement with ';'.` instead of the raw messages of the parser. A mistake is reported once, without the errors that only follow from it.
- Lines that end with a carriage return alone count as lines, as those that end with a line feed or with both, so the line and column of an error in such a document are those an editor shows.
- Two imports under the same name are an import conflict whose error proposes an alias, as `import clock.now as clockNow`. The same import written twice is a `Duplicate import` to remove.
- The error for a call that matches no function, or several equally well, names the function and the number of arguments. It no longer shows the values of the arguments.
- A policy nested too deeply is refused, and a decision that overflows the stack is INDETERMINATE.
- A policy whose body holds a condition that is always an error, such as `42;`, and an attribute condition that is `false` is NOT_APPLICABLE under every combining algorithm. Under `priority`, `unique` and `unanimous` it was INDETERMINATE.
- `priority`, `unanimous` and `unique` give the same decision, obligations and advice in every order of the policies. A failed policy blocks a decision only if it could have changed it.
- An operator on numbers or Boolean values, such as `-`, `*`, `<` or `^`, whose operand is an attribute value of a kind it cannot use, such as a text, is an error at once. It no longer waits for the value of its other operand. Only the left operand of `+` decides this, because a text on the left adds any right operand.
- Under `priority`, `unanimous` and `unique`, in a policy set and in the PDP, a policy whose condition is an error for the subscription no longer reads the attributes of its obligations, advice and transformation. The decision no longer waits for them, and a test run that records coverage decides at the same moment as the PDP.
- With enforced schemas for more than one subscription element, an element that violates its schema makes the document NOT_APPLICABLE, also when another element cannot be validated. Before, the same subscription was NOT_APPLICABLE or INDETERMINATE, and which one could change with a restart.
- In the coverage of a policy, a schema that is not enforced is no longer a condition. It is neither counted nor reported as a hit.
- In the coverage of a policy and of a policy set, each enforced schema that is evaluated is a hit of its own on its lines, with a branch for accepted and one for refused. The schemas of one subscription element are evaluated until one accepts it, and the elements until one is refused, so the report shows which schemas decided. Before, all enforced schemas of a policy were one hit, and the enforced schemas of a policy set had no hit of their own: the hit of the for-expression of a set showed whether schemas and for-expression matched together.
- In the coverage report, the outcome of a policy and of a policy set is a branch at the position the document starts at, and it counts what the document itself voted. Before, every outcome was a branch at the start of line 1 and counted as returned only when the decision of the PDP was the effect of the document. So a schema on line 1 shared its branch with the outcome, the policies of a set shared one branch, and a policy that permitted while the PDP denied was not counted as hit in the Policy Hit Ratio. The hit of a for-expression is a branch at the position of the for-expression, apart from the set and its policies on the same line.
- In `coverage.ndjson`, `matchedPolicyCount` counts the documents that returned their own effect at least once, policies and policy sets alike. Since policies have no target expression in 5.0, it counted only policy sets before.
- The SonarQube coverage report marks only the lines of the conditions, schemas, for-expressions and outcomes that were evaluated. Before, the first line of every document whose for-expression was evaluated was reported as well, also when it held an import or a comment, and a document whose for-expression was never matched showed its first line as not covered.
- The HTML coverage report and the coverage in the editor mark the first line of a policy set without a for-expression only if something on it was evaluated. Before, that line was marked as covered, also when it held an import or a comment.
- In `coverage.ndjson`, `fullyCoveredConditions` counts a for-expression and the outcome of a policy without conditions as fully covered when they were hit, as each of their branches reports with `fullyCovered`. Before, they never counted.
- The coverage reports show the enforced schemas, conditions, for-expressions and policies that no test reached as not covered, in the HTML report, the SonarQube report and `coverage.ndjson`, and they count in the ratios. Before, only what a test evaluated was reported, so a condition below a schema that refused every subscription, or a policy of a set that was never reached, was missing and the ratios were too high.
- In the coverage report, a policy or policy set whose own vote is an error counts on its outcome neither as returning its effect nor as not applicable. Before, it counted as not applicable, so the outcome could show as fully covered although no test made the document not apply.
- In the coverage of a test, a document added with its file, its resource or a file path is reported for that file under the name it is compiled with. Before, the name was searched for in the text, so a comment that held another declaration before the real one reported the coverage without its file and its source.
- In the coverage reports, a for-expression has two branches like a condition: it is fully covered when tests make it match and not match. Before, it was covered by one match. The SonarQube report shows each line with the same branches and the same covered state as the HTML report. Before, a line whose branches were only hit on the side that does not count, such as a for-expression that never matched, was marked as covered in SonarQube and as not covered in the HTML report, and a condition over several lines was reported on its first line only.
- In the coverage reports, a condition that is known when compiling, such as `true;`, has one branch and is covered once a test evaluates it. Before, it had two branches and could never be fully covered. An item with one branch, a constant condition or the outcome of a document without conditions, is covered once a test reaches it.
- `sapl test` writes the coverage only to `coverage.ndjson` in its output directory. Before, it also appended the coverage of every run to `target/sapl-coverage/coverage.ndjson` below the directory it was started in, a file that grew with each run and mixed old and new runs.
- In the coverage reports, each enforced schema, condition, for-expression, policy and policy set is covered when the tests took each of its branches: true and false for an expression, the effect of a policy and not applicable when it has conditions or an enforced schema, and for a policy set every effect of its policies, not applicable when it has a for-expression or an enforced schema, and the result of its default decision when each of its policies can be not applicable. Before, a policy set was covered once it was reached. Errors and `INDETERMINATE` are counted and shown, but never have to be covered. Before, an error of a condition was not counted at all, and an error of a for-expression counted as not matching.
- The HTML coverage report and the coverage in the editor show on every marked line the results of each item on it with their counts, for example `Condition: true 3, false 0, error 2`. Before, only a partly covered line had a hover, with the number of its covered branches.
- `coverage.ndjson` lists the coverage items of a document under `items`, each with its kind, its position, its branches and its hits for each result, instead of `branches` with true and false hits. `forExpressionTrueHits` and `forExpressionFalseHits` are removed. A file written by an earlier version is read without its items.
- `sapl test` keeps the coverage of scenarios that have the same requirement and scenario names in different test files. Before, only the coverage of one of them was reported.
- A document with enforced schemas validates faster. Each schema is compiled when the document is loaded and checks the subscription element as it is, without converting it to another JSON model.
- Every enforced schema is a condition of its own for the policy index, and documents that enforce the same schema on the same subscription element share one check. Before, all enforced schemas of a document were one check, and the same schema in two documents was checked twice.
- The SMTDD policy index of a policy that combines many predicates with `||` or `&&` is built in a time that grows with the size of the policy. Before, the time more than doubled with every further predicate, and a disjunction of 30 predicates took more than a minute.
- A document with an enforced schema that is no schema of the SAPL profile of JSON Schema is refused when it is loaded. Before, the document was loaded and the mistake decided: `{"type": "nope"}` made the document NOT_APPLICABLE for every subscription, and `{"required": "staffId"}` required nothing. The same holds for a schema that is not enforced and for the schema of a variable definition, which were not checked at all before.
- A document with an enforced schema whose reference leads back to its own schema without reading further into the value, such as `{"$ref": "#"}`, is refused when it is loaded. Before, the document was loaded and a subscription that reached the reference was INDETERMINATE.
- The trace of a decision names the PDP and the configuration for every policy and policy set. Before, only the entry of the PDP named them, and the entries of the policies and policy sets carried the placeholders `defaultPdpId` and `defaultConfigurationId`.
- A value nested so deeply that it overflows the stack while a decision is reported, compared or answered once no longer silences or ends a subscription. The subscriber gets INDETERMINATE and later decisions, decide-once over HTTP and RSocket answers INDETERMINATE, and the failure is logged instead of printed to stderr.
- A value nested deeper than 256 levels is an error of a JSON schema validation that says so. Before, the validation ran until the stack of the thread was exhausted.
- A deeply nested entity from a PIP no longer stops the decisions of a subscription.
- The attribute repository refuses before anything reaches a database: an address, a value to write and a value a filter compares with when nested deeper than 500 levels, a PDP id and a library no repository can hold, the character U+0000 in a value a filter compares with, a transaction of more than 100000 operations, and a text longer than 100000000 characters or a member name longer than 50000 in a value to write or its address.
- A transaction too large for Redis or PostgreSQL is rejected at once as too large, as for MongoDB, instead of making the attribute repository unreachable until the transaction times out.
- A subscriber no longer waits forever when the attribute broker cannot open an attribute, a value in PostgreSQL whose time to live ends at `infinity` no longer makes all attribute values of its PDP id unreachable, and when the tables in PostgreSQL are newer than the application the log names both versions.
- A failed load no longer ends the monitoring of a configuration source, and a file changed during the first load is loaded again.
- The local `sapl` commands load the same libraries and PIPs as the server.
- Applications with an embedded PDP read JSON values at the limits of the value model.
- Error messages are whole sentences.
- The API reference of the Attribute API describes the problem detail of a refused request, the answers without a body and the JSON of a read, list and count, without the Java type `JsonNode`.
- Native executables use GraalVM Community. GeoTools and spatial4j are no longer needed.
- The HTTP and RSocket clients of a remote PDP end the decision stream of a subscription that cannot be sent, for example one with a value nested deeper than 500 levels. The stream decides `INDETERMINATE` once and completes. It was opened again without end before.
- The documentation of the HTTP PIP lists `<http.get(requestSettings)>` and its five siblings as environment attributes with their description, instead of as attributes without one.
- The warnings of the JWT key server no longer contain its URL, which can carry credentials, and the JWT PIP writes each kind of warning or error at most once a minute.
- Very large values of `exp`, `nbf`, the clock skew and the maximum lifetime of a token no longer overflow in `<jwt.token>`.
- The documentation of the JWT PIP no longer lists HS256, HS384 and HS512 as verified. A token signed with them was never trusted.
- `sapl test --output` writes the HTML coverage report also when the node is started with `java -jar`. Before, the command ended with an error after the tests.
- A `functionCacheSize` of `0` turns the cache of function results off, as its documentation says. Before, the default size was used.
- HTTP Basic authentication with SAPL Node now works with non-ASCII passwords. The remote PDP client sends credentials in UTF-8.
- Remote PDP client logs report the type of failure without exposing exception messages, subscription secrets or server response text.
- If a subscription cannot be encoded as JSON, the HTTP decision stream returns INDETERMINATE once and ends without retrying.
- Closing an HTTP or RSocket PDP client ends its open decision streams and cancels pending requests and reconnects.
- The Java RSocket client example enables TLS.
- The Java RSocket client now defaults to TCP port 7000, matching SAPL Node. The `PORT` environment variable no longer selects the port.
- SAPL Node reads `PORT` for HTTP or HTTPS (default 8080) and `RSOCKET_PORT` for RSocket (default 7000). `SERVER_PORT` and `IO_SAPL_NODE_RSOCKET_PORT` still work and take precedence.
- Setting `spring.rsocket.server.port` no longer starts a second RSocket server in SAPL Node.
- SAPL Node starts with HTTP/2 enabled and serves decisions over both cleartext HTTP/2 (h2c) and HTTP/2 with TLS (h2).
