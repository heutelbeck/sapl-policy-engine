---
layout: default
title: Spring
parent: SDKs and APIs
nav_order: 603
---

## Spring SDK

This library integrates SAPL authorization into Spring Boot applications. You write authorization rules as external policy files, and SAPL enforces them at runtime without code changes or redeployment. For background on why and when to use policy-based authorization, see [Why SAPL?](../1_1_WhySAPL/).

The flow is straightforward. Your application sends an authorization subscription to the Policy Decision Point (PDP). The PDP evaluates its policies and returns a decision. If the decision carries constraints (obligations or advice), constraint handlers execute the appropriate logic before the result reaches the caller. Working examples covering common scenarios are at [sapl-demos](https://github.com/heutelbeck/sapl-demos).

## Quick Start

This walkthrough shows how the pieces fit together end to end. SAPL 5.0 needs Spring Boot 4.2.

**1. Add the SAPL BOM to your `pom.xml`.**

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>io.sapl</groupId>
            <artifactId>sapl-bom</artifactId>
            <version>5.0.0-SNAPSHOT</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

The SAPL BOM also manages the TOML and CSV data formats of Jackson in the versions SAPL needs. The core of Jackson stays the one Spring Boot manages. A project that inherits from `spring-boot-starter-parent` only has to import the SAPL BOM. A project that imports `spring-boot-dependencies` as a BOM has to declare the SAPL BOM before it, because Maven takes the version from the first BOM that manages a dependency:

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>io.sapl</groupId>
            <artifactId>sapl-bom</artifactId>
            <version>5.0.0-SNAPSHOT</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-dependencies</artifactId>
            <version>4.2.1</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

Without the SAPL BOM, or with the SAPL BOM after `spring-boot-dependencies`, the application gets the older TOML and CSV data formats that Spring Boot manages, and SAPL does not work with them.

Released SAPL artifacts are available from Maven Central. If you intentionally test unreleased SAPL builds, use the matching `-SNAPSHOT` version and add the Central Portal snapshots repository.

**2. Add the starter dependency.**

```xml
<dependency>
    <groupId>io.sapl</groupId>
    <artifactId>sapl-spring-boot-starter</artifactId>
</dependency>
```

**3. Configure the embedded PDP** in `application.properties`.

```properties
io.sapl.pdp.embedded.enabled=true
io.sapl.pdp.embedded.pdpConfigType=RESOURCES
io.sapl.pdp.embedded.policiesPath=/policies
```

This tells SAPL to run a PDP inside your application and load policies from `src/main/resources/policies/`.

**4. Enable SAPL method security.**

```java
@Configuration
@EnableWebSecurity
@EnableSaplMethodSecurity  // for blocking applications
// or @EnableReactiveSaplMethodSecurity for WebFlux
public class SecurityConfig {
}
```

**5. Annotate a method.**

```java
@PreEnforce(
    subject = "authentication.name",
    action = "'read'",
    resource = "{ 'id': #id, 'ownerId': @bookOwnershipService.ownerOf(#id) }"
)
public Book findById(Long id) {
    return bookRepository.findById(id);
}
```

The `@bookOwnershipService` expression calls a Spring bean before the repository method runs. The policy can then compare the authenticated user with the owner of the requested book.

**6. Write a policy** in `src/main/resources/policies/books.sapl`.

```
policy "users can read their own books"
permit
  action == "read";
  subject == resource.ownerId;
```

When someone calls `findById(42)`, SAPL checks whether the authenticated user owns book 42. If yes, the method runs. If no, an `AccessDeniedException` is thrown.

That is the basic pattern. The annotation tells SAPL what to check. The policy decides the outcome.

## Method Security

Method security is where most applications start with SAPL. You annotate methods, and SAPL intercepts the calls to enforce policies. This assumes you have `spring-boot-starter-web` (for servlet) or `spring-boot-starter-webflux` (for reactive) in your dependencies.

### Blocking Applications

For servlet-based Spring Web applications, enable method security and use `@PreEnforce` or `@PostEnforce`.

```java
@Configuration
@EnableSaplMethodSecurity
public class SecurityConfig {
}
```

**`@PreEnforce`** checks authorization before the method runs.

```java
@PreEnforce
public void deleteBook(Long id) {
    bookRepository.deleteById(id);
}
```

If the PDP does not return `PERMIT`, the method never executes.

**`@PostEnforce`** checks authorization after the method runs, with access to the return value.

```java
@PostEnforce(resource = "returnObject")
public Book findById(Long id) {
    return bookRepository.findById(id);
}
```

This is useful when the decision depends on the returned data, or when you want the policy to transform the result. The return object is serialized to JSON for the authorization subscription, so make sure your domain classes are Jackson-serializable. Either follow standard JavaBean conventions, or add Jackson annotations where needed.

### Reactive Applications

For WebFlux applications, use the reactive variant.

```java
@Configuration
@EnableReactiveSaplMethodSecurity
public class SecurityConfig {
}
```

The same `@PreEnforce` and `@PostEnforce` annotations work here. They integrate with the reactive pipeline instead of blocking. One restriction is worth knowing about. `@PostEnforce` on reactive methods only works with `Mono`, not `Flux`. The resource value must be a single object, not a stream. If you need to enforce on a `Flux` return type, apply the policy at a different layer such as filtering inside the publisher, or use `@PreEnforce` together with query-rewriting obligations.

### How Enforcement Works

The annotations are convenient. To use them well, it helps to understand what happens behind the scenes. This section walks through the enforcement lifecycle so you can reason about behavior.

#### The Deny Invariant

One rule governs all enforcement. Only `PERMIT` grants access. The PDP can return five possible decisions (`PERMIT`, `DENY`, `SUSPEND`, `INDETERMINATE`, `NOT_APPLICABLE`). Only `PERMIT` ever results in access being granted. Everything else means denial. Streaming PEPs that honour `SUSPEND` pause the data flow without terminating the subscription, so a later `PERMIT` resumes it. One-shot PEPs treat `SUSPEND` as `DENY`. See [Authorization Decisions](../2_3_AuthorizationDecisions/) for the per-decision PEP semantics.

A decision from the PDP looks like this.

```json
{
  "decision": "PERMIT",
  "obligations": [{ "type": "logAccess", "message": "Salary data accessed" }],
  "advice": [{ "type": "notifyAdmin" }]
}
```

The `decision` field is always present. The other fields are optional. The `obligations` and `advice` arrays carry JSON objects, by convention with a `type` field for handler dispatch. When `resource` is present in the decision, it replaces the method's return value entirely.

A `PERMIT` with obligations is not a free pass. The PEP checks that every obligation in the decision has a registered handler. If even one obligation cannot be fulfilled, the PEP treats the decision as a denial. If a handler accepts responsibility for an obligation but fails during execution, that also results in denial. Advice is softer. The PEP tries to execute advice handlers too. If one fails, it logs the failure and moves on. Advice never causes denial.

| Aspect | Obligation | Advice |
|---|---|---|
| All handled? | Required. Unhandled obligations deny access (`AccessDeniedException`). | Optional. Unhandled advice is silently ignored. |
| Handler failure | Denies access (`AccessDeniedException`). | Logs a warning and continues. |

This means you can always trust that if your method runs, every obligation attached to the decision has been successfully enforced.

#### Enforcement Locations

Enforcement does not happen at a single checkpoint. Constraint handlers can intervene at different points in the request lifecycle. SAPL models each point as a distinct *signal*. A handler attaches to a particular signal type, and the PEP fires that signal at the matching lifecycle point.

For request-response methods, the relevant signals are the following.

| Signal | Fires when | Typical handler |
|---|---|---|
| `DecisionSignal` | Authorization decision arrives | Logging, audit, notification. |
| `InputSignal` | Before the method runs (with arguments) | Argument inspection or transformation in `@PreEnforce`. |
| `OutputSignal<T>` | After the method returns (with return value) | Transform, filter, or replace the result. |
| `ErrorSignal` | Method throws | Transform or observe the error. |

There are additional signals for reactive lifecycle events (`SubscriptionSignal`, `CancelSignal`, `CompleteSignal`, `TerminationSignal`, `AfterTerminationSignal`). They behave the same way. A handler attaches to a signal, the PEP fires it at the right moment.

#### `@PreEnforce` Lifecycle

When you annotate a method with `@PreEnforce`, here is the sequence.

The PEP builds an authorization subscription from the SpEL expressions in the annotation (or from defaults if you left them out) and sends it to the PDP as a one-shot request. The PDP evaluates the subscription against all matching policies and returns a single decision.

If the decision is anything other than `PERMIT`, the PEP throws an `AccessDeniedException` immediately. Your method never runs.

If the decision is `PERMIT`, the PEP resolves all constraint handlers. It walks through the obligations and advice attached to the decision and checks which registered handlers claim responsibility for each one. If any obligation has no matching handler, the PEP denies access right there, because it cannot guarantee the obligation will be enforced.

With handlers resolved, execution proceeds through the signals in order. `DecisionSignal` handlers run first (logging, audit). Then `InputSignal` handlers run, which can transform method arguments if the policy requires it. Then your actual method executes. After the method returns, `OutputSignal` handlers apply (resource replacement if the decision included one, mapping handlers, consumer handlers). If any obligation handler fails at any stage, the PEP throws `AccessDeniedException`.

One important consequence is worth calling out. If your method performs a database write and an obligation handler fails after the method has returned, the PEP throws `AccessDeniedException`. With the automatic transaction ordering described in [Transaction Integration](#transaction-integration) below, this exception propagates through the `TransactionInterceptor` and triggers a rollback. The database write does not persist.

#### `@PostEnforce` Lifecycle

`@PostEnforce` inverts the order. Your method runs first, regardless of the authorization outcome. Only after it returns does the PEP build the authorization subscription (now including `returnObject` as a SpEL variable) and consult the PDP.

This means the PDP can make decisions based on the actual data your method produced. For example, a policy might permit access to a document only if the document's classification level is below a threshold. That is something you can only check after loading the document.

If the decision is not `PERMIT`, the PEP discards the return value and throws `AccessDeniedException`. The method ran and its side effects happened. If the method modified a database, the transaction ordering described below ensures a rollback.

If the decision is `PERMIT`, constraint handlers proceed through the same stages as `@PreEnforce`, minus the `InputSignal` handlers (since the method has already run). `OutputSignal` handlers can still transform the result before it reaches the caller.

There is one subtlety worth keeping in mind. Because the method runs before the PDP is consulted, if the method itself throws an exception, that exception propagates directly. The PDP is never called. There is no return value to include in the subscription, and no point in authorizing a failed operation.

SAPL PEP libraries share a single unified enforcement model. It is a strict fail-closed state machine over the five decision verbs, where only `PERMIT` grants access and only an explicit `SUSPEND` pauses a stream without terminating it. See [Authorization Decisions](../2_3_AuthorizationDecisions/) for the decision-verb semantics.

### Building the Authorization Subscription

Every authorization check sends a subscription to the PDP with four components.

- **subject** Who is making the request.
- **action** What they are trying to do.
- **resource** What they are trying to access.
- **environment** Contextual information such as time or IP address.

By default SAPL collects everything it can find, which creates verbose subscriptions. In practice you will want to be explicit.

```java
@PreEnforce(
    subject  = "authentication.principal",
    action   = "'delete'",
    resource = "#book"
)
public void deleteBook(Book book) { ... }
```

The values are Spring Expression Language (SpEL) expressions. The evaluation context exposes a few useful root variables.

- `authentication` The current Spring Security `Authentication`.
- `#paramName` Method parameters by name (such as `#orderId`).
- `@beanName` Spring beans (such as `@userService.checkAccess()`).
- `methodInvocation` The method invocation itself, including its method and arguments.
- `returnObject` The method's return value (only available in `@PostEnforce`).

A few patterns you will see often.

```java
// Use the username as subject
subject = "authentication.name"

// Use a literal string as action
action = "'create-report'"

// Use a method parameter as resource
resource = "#orderId"

// Call a bean method
subject = "@userService.getCurrentUserProfile()"

// Build a custom object inline
resource = "{ 'type': 'book', 'id': #id }"

// Supply the current date in the environment
environment = "{ 'currentDate': T(java.time.LocalDate).now().toString() }"
```

### Combining `@PreEnforce` and `@PostEnforce`

You can use both annotations on the same method. Both must permit for the result to reach the caller.

```java
@PreEnforce(action = "'read'")
@PostEnforce(resource = "returnObject")
public Document getDocument(Long id) { ... }
```

You cannot mix SAPL annotations with Spring Security annotations like `@PreAuthorize` on the same method. Choose one authorization mechanism per method.

### Streaming Enforcement with `@StreamEnforce`

`@PreEnforce` and `@PostEnforce` make a single authorization decision and either let the method run or deny it. They suit request-response endpoints. For methods that return a `Flux<T>`, the decision is rarely a single point in time. The same subscription stays open while the policy evaluates against attribute streams that may change. SAPL exposes a third method-security annotation for this case.

```java
@StreamEnforce
public Flux<Reading> sensorReadings(String deviceId) {
    return readings.streamFor(deviceId);
}
```

`@StreamEnforce` consumes a continuous stream of authorization decisions from the PDP. As decisions change, the PEP lets items flow, drops them silently, or terminates the subscription accordingly. The annotation only applies to methods that return a `Flux`. For `Mono` returns use `@PreEnforce`/`@PostEnforce`.

#### How Decisions Affect the Subscription

Every decision the PDP emits during the lifetime of the subscription has one of five verbs, and each maps to a single observable effect.

| PDP decision | Effect on the subscription |
|---|---|
| `PERMIT` | Items from the protected method flow through to the subscriber. |
| `SUSPEND` | Items are silently dropped. The subscription stays open. A later `PERMIT` resumes the flow. |
| `INDETERMINATE` | The subscription terminates with an `AccessDeniedException`. |
| `NOT_APPLICABLE` | The subscription terminates with an `AccessDeniedException`. |
| `DENY` | The subscription terminates with an `AccessDeniedException`. |

Under the strict fail-closed discipline, `INDETERMINATE`, `NOT_APPLICABLE`, and a `PERMIT` whose decision-scoped enforcement fails all terminate the subscription with an `AccessDeniedException`. Only an explicit `SUSPEND` from the PDP silences (rather than terminates) the subscription. Operators who want `NOT_APPLICABLE` to silence rather than terminate set the combining algorithm's `defaultDecision` to `SUSPEND` at the PDP level, producing a real `SUSPEND` decision the streaming PEP then routes through suspension.

A subscription that has been silenced by a `SUSPEND` resumes the moment the PDP emits a `PERMIT` again. This is the use case the `suspend` verb in policies was designed for. See [Authorization Decisions](../2_3_AuthorizationDecisions/) for the policy-side semantics.

Per-item obligation failure also terminates the subscription, with an `AccessDeniedException` carrying a message indicating the per-item discharge failure. The strict fail-closed default removes the prior `terminateOnItemEnforcementFailure` annotation flag: per-item failure is now unconditionally terminal, matching strict `@PreEnforce` semantics on a per-item timeline.

#### Two Flags

`@StreamEnforce` carries two Boolean flags, both defaulting to `false`. Each addresses one orthogonal concern.

```java
@StreamEnforce(
    signalTransitions     = boolean,  // default false
    pauseRapDuringSuspend = boolean   // default false
)
```

**`signalTransitions`**. Surfaces every suspend/resume boundary to the subscriber as a non-terminal exception on the error channel. When `false` (the default), boundary transitions are silent: the subscriber sees items while permitted and silence while suspended, with no programmatic notification of the transition itself. When `true`, the subscriber receives an `AccessDeniedException` (with the suspend reason) every time the subscription is silenced, and an `AccessGrantedException` every time it resumes. Both directions are gated symmetrically by the same flag. Terminal denies bypass the gate entirely and surface as a normal Reactor terminal error regardless. Subscribers that want to render UI state changes per transition (e.g. "stream paused, waiting for access") opt in to `signalTransitions=true`.

**`pauseRapDuringSuspend`**. Controls the underlying connection while the subscription is silenced. With the default `false`, the protected method's `Flux` stays subscribed throughout the silenced period. Items keep arriving from upstream and are silently dropped on the way to the subscriber. Lower latency on resume. Preserves whatever state upstream holds (subscription IDs, message offsets, etc.). With `true`, the upstream subscription is disposed when the subscription is silenced and re-established when the subscription resumes. Stops upstream side effects during suspension at the cost of paying re-subscription latency on resume. Opt in for upstream sources with expensive side effects that must not run when the subscriber is denied access.

#### Backpressure Transparency

`@StreamEnforce` does not change the backpressure characteristics of the protected stream. The subscriber's `request(N)` propagates through the wrapper to the protected `Flux`. A demand-respecting source (database cursor, paginated feed, iterable adapter) sees real demand and backpressures upstream accordingly. An unbounded source remains unbounded. The wrapper carries no hidden buffer. Items that are silently dropped under `SUSPEND` are accounted for by an extra single-item request to the upstream, so `request(N)` continues to mean "up to N delivered items" regardless of how many items the gate drops along the way. When `pauseRapDuringSuspend = true`, outstanding subscriber demand is replayed to the fresh upstream subscription on resume.

#### Three Common Patterns

The flag combinations encode the three behavioural patterns most streaming endpoints want.

**Terminate on deny.** The subscription should end the moment access is revoked, and the subscriber should know.

```java
@StreamEnforce
public Flux<Trade> liveTrades() { ... }
```

Defaults are sufficient. A `DENY` from the PDP terminates the subscription with `AccessDeniedException`. A `SUSPEND` keeps the subscription alive but silently drops items. The subscriber sees data while permitted and a terminal error if denied. This matches subscription-based business models where service delivery should stop when the subscriber's contract ends.

**Drop while suspended, silent transitions.** The subscription should survive deny windows transparently. The subscriber sees data when permitted and silence otherwise, with no boundary events.

```java
@StreamEnforce
public Flux<TelemetryEvent> telemetry() { ... }
```

Same defaults. The difference is in the policy, use the `suspend` verb instead of `deny` for the deny windows. The PDP returns `SUSPEND`, items are silently dropped, the subscription stays open. When the policy returns `PERMIT` again, items resume. Useful for legacy clients that cannot renegotiate connections, or when revealing the deny condition itself would leak information.

**Survive deny with explicit transition signals.** The subscription should survive, and the subscriber wants to know about every boundary.

```java
@StreamEnforce(signalTransitions = true)
public Flux<MarketData> marketData() { ... }
```

The PDP returns `SUSPEND` for windows where access should pause. The PEP emits a non-terminal `AccessDeniedException` every time the subscription is silenced and an `AccessGrantedException` every time it resumes. The subscriber observes these on the error channel and can update UI state, log the boundary, or trigger client-side replay logic. The subscription itself stays open across all transitions until either the client cancels or the PDP issues a terminal `DENY`.

For the third pattern, a helper class `TransitionSignals` ships with the PEP for translating those non-terminal exceptions into application-level callbacks. See [Streaming Constraint Handlers](#streaming-constraint-handlers) below.

#### Subscription, Action, and Resource

`@StreamEnforce` carries the same SpEL slots as `@PreEnforce` for shaping the authorization subscription.

```java
@StreamEnforce(
    subject  = "authentication.principal",
    action   = "'subscribe'",
    resource = "#deviceId"
)
public Flux<Reading> sensorReadings(String deviceId) { ... }
```

When omitted, defaults are derived from the method invocation as for the request-response annotations. See [Building the Authorization Subscription](#building-the-authorization-subscription) above.

#### Streaming Constraint Handlers

The same `ConstraintHandlerProvider` mechanism that powers `@PreEnforce` and `@PostEnforce` applies. Per-item handlers attach to the `OutputSignal` and run on every emitted item. Decision-scoped handlers attach to the `DecisionSignal` and run once per decision arrival. See [Constraints](#constraints) below.

For the recoverable pattern, the helper:

```java
@GetMapping(value = "/feed", produces = MediaType.APPLICATION_NDJSON_VALUE)
public Flux<ServerSentEvent<Quote>> feed() {
    return TransitionSignals.onTransitions(
            quoteService.liveQuotes(),
            suspended -> log.info("Stream suspended: {}", suspended.getMessage()),
            granted   -> log.info("Stream resumed: {}", granted.getMessage()))
        .map(quote -> ServerSentEvent.<Quote>builder().data(quote).build());
}
```

translates the non-terminal `AccessDeniedException` / `AccessGrantedException` events emitted under `signalTransitions=true` into ordinary callbacks, then re-emits a clean `Flux<T>` to the downstream consumer.

### Transaction Integration

When a `@PreEnforce` or `@PostEnforce` method is also `@Transactional`, an obligation handler failure must trigger a transaction rollback. Consider this service method.

```java
@Transactional
@PreEnforce
public Order createOrder(OrderRequest request) {
    return orderRepository.save(new Order(request));
}
```

If the PDP returns `PERMIT` with an obligation, and the obligation handler fails after the method has successfully saved the order, the correct behavior is to roll back the database transaction. The order should not persist if the obligation cannot be fulfilled.

#### Automatic AOP Order Adjustment

When you enable SAPL method security via `@EnableSaplMethodSecurity` or `@EnableReactiveSaplMethodSecurity`, the transaction interceptor order is automatically adjusted so that the transaction boundary wraps the SAPL enforcement interceptors. No manual configuration is required.

This places the interceptors in the correct order from outermost to innermost.

1. Spring Security `@PreAuthorize` (order 500). Fast deny, no transaction started.
2. `TransactionInterceptor` (order `Integer.MAX_VALUE - 3`). Begins the transaction.
3. SAPL `@PreEnforce` (order `Integer.MAX_VALUE - 1`).
4. SAPL `@PostEnforce` (order `Integer.MAX_VALUE`). Innermost.
5. The actual method executes.

When a SAPL obligation handler throws after the method returns, the exception propagates outward through the `TransactionInterceptor`, which rolls back the transaction.

The automatic adjustment only applies when the transaction advisor still has Spring's default order. If you have explicitly configured a custom order via `@EnableTransactionManagement(order = ...)`, your setting is preserved.

For reactive methods returning `Mono`, the constraint handlers are wired into the reactive pipeline. The `ReactiveTransactionManager` sees the error signal within the pipeline and rolls back automatically, independent of AOP interceptor ordering.

#### Disabling Automatic Adjustment

If the automatic reordering conflicts with your specific AOP interceptor ordering requirements, you can disable it.

```properties
io.sapl.method-security.adjust-transaction-order=false
```

With this property set, the transaction interceptor keeps its default order. Be aware that in blocking scenarios, this means obligation handler failures after a successful method call will not trigger a rollback. The database might be left in an inconsistent state.

## HTTP Request Security

Beyond method security, you can apply SAPL to the HTTP layer. This protects endpoints based on request attributes before any controller code runs and lets policy obligations shape the request that reaches the controller, the response that goes back to the client, and the deny page rendered when access is refused.

### Servlet Wiring

Apply SAPL to `HttpSecurity` through the dedicated configurer the starter ships. One call wires the authorization manager, the HTTP PEP filter, and the access-denied handler.

```java
import static io.sapl.spring.pep.http.servlet.SaplHttpSecurityConfigurer.saplHttp;
import static org.springframework.security.config.Customizer.withDefaults;

@Bean
SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
    return http.with(saplHttp(), withDefaults())
               .formLogin(withDefaults())
               .httpBasic(withDefaults())
               .build();
}
```

`saplHttp()` is `io.sapl.spring.pep.http.servlet.SaplHttpSecurityConfigurer.saplHttp()`. The configurer pulls `SaplAuthorizationManager`, `SaplAccessDeniedHandler`, and `SaplHttpPepFilter` from the application context. All three are deployed by `AuthorizationManagerConfiguration` as `@ConditionalOnMissingBean` beans, so applications can override any of them by declaring their own bean of the same type.

### Reactive Wiring

Reactive applications use the dedicated reactive configurer, applied
explicitly to `ServerHttpSecurity`.

```java
import io.sapl.spring.pep.http.reactive.SaplServerHttpSecurityConfigurer;
import static org.springframework.security.config.Customizer.withDefaults;

@Bean
SecurityWebFilterChain filterChain(ServerHttpSecurity http, ApplicationContext context) {
    SaplServerHttpSecurityConfigurer.apply(http, context);
    return http.formLogin(withDefaults()).httpBasic(withDefaults()).build();
}
```

`SaplServerHttpSecurityConfigurer.apply(http, context)` pulls
`ReactiveSaplAuthorizationManager`, `SaplServerAccessDeniedHandler`, and
`SaplHttpPepWebFilter` from the application context. All three are deployed
by `AuthorizationManagerConfiguration` as `@ConditionalOnMissingBean` beans,
so applications can override any of them by declaring their own bean of the
same type.

The reactive backend fires the same five signals as the servlet backend
(documented below) and the request serializer exposes the same field names
on both stacks. The full schema is documented in
[The HTTP Request Shape](#the-http-request-shape) below.

### The HTTP Request Shape

The default subscription factory serialises the inbound request and
places it on both `action` and `resource`. Both stacks (servlet and
reactive) emit the same field layout, so a single policy works against
either backend. The shape is intentionally close to a normalised request
view: top-level URL parts where they are most useful, grouped peer
information under `client`/`server`, and parsed forwarding-header data
under `forwarded` so policies do not have to split the headers
themselves.

A typical request behind a TLS-terminating reverse proxy serialises to:

```json
{
  "method": "GET",

  "url":             "https://api.example.com:8443/myapp/users/42?role=admin",
  "scheme":          "https",
  "host":            "api.example.com",
  "port":            8443,
  "path":            "/myapp/users/42",
  "query":           "role=admin",
  "queryParameters": { "role": ["admin"] },

  "contextPath":     "/myapp",
  "applicationPath": "/users/42",

  "isSecure": true,

  "client": {
    "address": "203.0.113.7",
    "host":    "client.example.com",
    "port":    54402
  },
  "server": {
    "address": "10.0.0.1",
    "host":    "internal-host",
    "port":    8443
  },

  "headers": {
    "host":            ["api.example.com"],
    "authorization":   ["Bearer ..."],
    "x-forwarded-for": ["198.51.100.1, 203.0.113.7"]
  },
  "cookies": [
    { "name": "session", "value": "abc123" }
  ],

  "forwarded": {
    "for":   ["198.51.100.1", "203.0.113.7"],
    "host":  "api.example.com",
    "proto": "https",
    "port":  443
  },

  "contentType":       "application/json",
  "contentLength":     142,
  "characterEncoding": "UTF-8"
}
```

#### URL parts

| Field | Description |
|---|---|
| `method` | HTTP method (`GET`, `POST`, ...). |
| `url` | The full request URL including the query string. |
| `scheme` | `http` or `https` as observed at this hop. |
| `host` | The host the client addressed (from the URI on the reactive stack, from the `Host` header on the servlet stack). |
| `port` | The matching port. |
| `path` | The request path only, without scheme, host, or query. Replaces the older `requestedURI`. |
| `query` | The raw query string with no leading `?`. Absent when the request has no query. |
| `queryParameters` | The query string parsed into a multi-valued map; values are URL-decoded. Absent when the request has no query. Form-encoded request bodies are not exposed here; they are not authorization input by default. |
| `contextPath` | The servlet context root, usually `""` for Spring Boot apps. |
| `applicationPath` | `path` with `contextPath` stripped. Useful when the app is mounted under a context root. |
| `isSecure` | `true` iff `scheme == "https"` for this hop. Behind TLS-terminating proxies this reflects the proxy-to-app leg, not the user-to-proxy leg. Use `forwarded.proto` for end-to-end. |

#### Connection peer information

| Field | Description |
|---|---|
| `client.address` | The direct peer's IP. Behind a reverse proxy this is the proxy IP, not the original client. |
| `client.host` | Reverse-DNS name of the direct peer (or the IP). |
| `client.port` | Direct peer port. |
| `server.address` | The bind interface IP this hop landed on. |
| `server.host` | The bind interface name. |
| `server.port` | The bind port. |

#### Headers, cookies

| Field | Description |
|---|---|
| `headers` | A map from lowercase header name to a list of values. Lowercased to match HTTP/2 wire format and Spring's case-insensitive `HttpHeaders` contract; policies should always read with lowercase keys. |
| `cookies` | A list of `{name, value}` objects. |

#### Forwarded chain

When standard reverse-proxy forwarding headers are present, a parsed
view sits at `forwarded`. RFC 7239 `Forwarded` is preferred. The legacy
`X-Forwarded-{For,Host,Proto,Port}` family is the fallback. The
`forwarded` block is omitted entirely when no relevant header is
present.

| Field | Description |
|---|---|
| `forwarded.for` | The forwarding chain left-to-right; element `[0]` is the original client when the policy trusts the chain. |
| `forwarded.host` | The original `Host` the user typed. |
| `forwarded.proto` | The original scheme (`http` or `https`), normalised to lowercase. |
| `forwarded.port` | The explicit forwarded port, when signalled. |

The serializer parses these headers but does not judge whether to
trust them. Whether to honour the chain is a policy decision. Typical
patterns gate on `client.address` being in a trusted proxy range.
For SAPL to receive Spring's own rewritten request URI/host/scheme
(based on these headers), wire `ForwardedHeaderTransformer` (reactive)
or `ForwardedHeaderFilter` (servlet) per the Spring documentation.

#### Body metadata

| Field | Description |
|---|---|
| `contentType` | Request body media type, when set. |
| `contentLength` | Body length in bytes, when known (`>=0`). |
| `characterEncoding` | Body charset, when set. |

The body itself is not exposed by the serializer because reading it at
the authorization point would consume the single-shot input stream.
Policies that need to inspect bodies require a separate mechanism.

#### Distinguishing localhost from a custom domain

The most common host-based check works directly:

```sapl
permit
    resource.host == "api.example.com" |
    resource.host == "internal.example.com";
```

Behind a reverse proxy, `host` reflects what this hop saw. To check
the host the client actually used, also consult `forwarded.host`:

```sapl
permit
    resource.host == "api.example.com" |
    resource.forwarded.host == "api.example.com";
```

### Customizing the Authorization Subscription

By default both authorization managers serialize the inbound request and place it on `action` and `resource`, with the resolved `Authentication` on `subject` and `environment` left undefined. That default is verbose. Most applications eventually want a tighter shape that lines up with what their policies actually reference.

The shape is owned by an `AuthorizationSubscriptionFactory` (servlet) or `ReactiveAuthorizationSubscriptionFactory` (reactive) bean. The starter registers a default factory under `@ConditionalOnMissingBean`. Three override paths are available, in increasing order of locality.

Replace the global factory bean. A single `@Bean` of `AuthorizationSubscriptionFactory` (or its reactive sibling) replaces the default everywhere.

```java
@Bean
AuthorizationSubscriptionFactory subscriptionFactory(ObjectMapper mapper) {
    return (auth, request) -> AuthorizationSubscription.of(
            auth.getName(),
            request.getMethod(),
            Map.of("path", request.getRequestURI(), "tenant", request.getHeader("X-Tenant")),
            mapper);
}
```

Override per filter chain via the configurer. The customizer parameter of `http.with(saplHttp(), ...)` carries the same fluent setter. This is the right place when one chain wants a different subscription shape from another.

```java
http.with(saplHttp(), c -> c.subscriptionFactory(
        (auth, req) -> AuthorizationSubscription.of(auth.getName(),
                req.getMethod(), req.getRequestURI(), mapper)));
```

The reactive form is the same idea, with the second `apply(...)` overload taking the customizer:

```java
SaplServerHttpSecurityConfigurer.apply(http, context, c -> c.subscriptionFactory(
        (auth, exchange) -> Mono.just(AuthorizationSubscription.of(auth.getName(),
                exchange.getRequest().getMethod().name(),
                exchange.getRequest().getURI().getPath(), mapper))));
```

The reactive factory returns `Mono<AuthorizationSubscription>` so it can enrich the subscription asynchronously (for example resolving subject attributes from a reactive store) without blocking the event loop. Synchronous customizations stay one-line via `Mono.just(...)`.

Replace the manager outright. When you need behaviour beyond shaping the subscription (for example pre-authorization caching), construct your own `SaplAuthorizationManager` (or its reactive sibling) and pass it through `c.authorizationManager(...)`. The configurer then skips the factory lookup entirely.

### What the HTTP PEP Fires

Five signals reach the planner over the course of a single HTTP exchange. Constraint handlers attach to whichever fits the work they do.

| Signal                       | Fires from                                                                                | Carrier                | Typical handler                                                                 |
|------------------------------|-------------------------------------------------------------------------------------------|------------------------|---------------------------------------------------------------------------------|
| `DecisionSignal`             | The authorization manager (servlet or reactive)                                           | `AuthorizationDecision` | Audit logging, metrics, decision-tagged side effects.                          |
| `HttpRequestSignal`          | The authorization manager                                                                 | `HttpRequest`          | Read-only request observation (audit, structured access logs, rate limiting).   |
| `HttpRequestMutationSignal`  | The HTTP PEP filter pre-chain (`SaplHttpPepFilter` / `SaplHttpPepWebFilter`)              | `MutableHttpRequest`   | Inject headers or attributes that downstream filters and the controller see.    |
| `HttpResponseSignal`         | The HTTP PEP filter post-chain                                                            | `MutableHttpResponse`  | Read or replace status, headers, and body produced by the controller.           |
| `HttpDenialSignal`           | The access-denied handler (`SaplAccessDeniedHandler` / `SaplServerAccessDeniedHandler`)   | `MutableHttpResponse`  | Shape the deny response for an authenticated denial (status, headers, body, redirect). |

The authorization manager stores the active `EnforcementPlan` on a request or exchange attribute keyed by `HttpEnforcementContext.PLAN_ATTRIBUTE` so the downstream PEP filter and access-denied handler find the same plan and dispatch additional signals against it.

`HttpRequestSignal` carries an `org.springframework.http.HttpRequest` view of the inbound request. Mappers are not admissible at this signal because the manager treats the request as read-only at the authorization point. For request mutation use `HttpRequestMutationSignal`, which fires on the permit path before the controller runs.

`HttpResponseSignal` fires only on the normal-return path. If the chain throws, the buffered response is discarded and the exception propagates so the standard Spring error pipeline can produce its own response. Authenticated denials route through the SAPL access-denied handler and fire `HttpDenialSignal` instead. Anonymous denials route through Spring Security's `AuthenticationEntryPoint` (typically a login redirect or a 401 challenge) and never reach the SAPL deny handler.

### MutableHttpRequest and MutableHttpResponse

`MutableHttpRequest` and `MutableHttpResponse` are SAPL abstractions over the underlying request and response on either backend. Handlers see this interface and write portable code. Servlet implementations live under `io.sapl.spring.pep.http.servlet`, reactive implementations under `io.sapl.spring.pep.http.reactive`. Cast to a backend type only when a feature outside the interface is required.

```java
public interface MutableHttpRequest {
    void setHeader(String name, String value);
    void addHeader(String name, String value);
    void removeHeader(String name);
    void setAttribute(String name, Object value);
    HttpRequest snapshot();
    boolean isModified();
}

public interface MutableHttpResponse {
    boolean setStatusCode(HttpStatusCode status);
    boolean setStatusCode(int statusValue);
    HttpStatusCode getStatusCode();
    void setHeader(String name, String value);
    void addHeader(String name, String value);
    void removeHeader(String name);
    HttpHeaders headers();
    String getBody();
    void setBody(String body);
    void writeBody(String contentType, String body);
    boolean isModified();
}
```

`setStatusCode` returns `boolean` to match the reactive `ServerHttpResponse.setStatusCode` contract: `true` when the status was applied, `false` when the response is already committed. Servlet implementations always return `true` since the buffered status is set on a buffer, not on the underlying response. Most callers ignore the return value.

`isModified()` ticks for every typed mutation. The PEP filter uses it to skip forwarding the request wrapper down the chain when the obligation handler observed without changing anything. The access-denied handler uses it together with the plan's denial-signal entry list to decide whether to commit the obligation-shaped response or fall back to Spring's default 403.

### Performance Characteristics

The HTTP PEP filter wraps the request and response only when it has work to do. It checks the active plan for handlers scheduled at `HttpRequestMutationSignal` and `HttpResponseSignal` before installing either wrapper. The common case (a permit decision with no HTTP signal handlers) runs against the raw request and response with no extra copy.

When response-side handlers are scheduled, the filter installs a buffering wrapper that captures every controller byte in memory and re-emits it on commit. This makes body inspection and rewrite possible but is unsuitable for unbounded streaming bodies. Constraint handler authors who need response shaping should be aware of the in-memory capture. Routes that intentionally stream large payloads should not register response-signal handlers.

When request-side handlers are scheduled, the filter installs a header-override wrapper, fires the mutation signal, and only forwards the wrapper to the chain when at least one handler actually called a setter. Pure observation handlers cost nothing beyond the signal dispatch.

### Constraint Handlers at the HTTP Layer

Constraint handlers attach to HTTP signals exactly the way they attach to method-security signals. The provider returns a list of `ScopedConstraintHandler` entries scoped to the signal each handler should fire on. See [Writing Custom Handlers](#writing-custom-handlers) below for the general shape.

A short example, an obligation that injects an `X-Tenant` header on the request before the controller runs:

```java
@Component
public class TenantHeaderHandler implements ConstraintHandlerProvider {

    @Override
    public List<ScopedConstraintHandler> getConstraintHandlers(
            Value constraint, Set<SignalType> supportedSignals) {

        if (!ConstraintHandlerProvider.constraintIsOfType(constraint, "tenant-header")) {
            return List.of();
        }
        if (!supportedSignals.contains(Signal.HttpRequestMutationSignal.SIGNAL_TYPE)) {
            return List.of();
        }
        if (!(constraint instanceof ObjectValue obj)
                || !(obj.get("value") instanceof TextValue(String tenant))) {
            return List.of();
        }
        ConstraintHandler.Consumer<MutableHttpRequest> handler =
                request -> request.setHeader("X-Tenant", tenant);
        return List.of(new ScopedConstraintHandler(
                handler, Signal.HttpRequestMutationSignal.SIGNAL_TYPE, 0));
    }
}
```

The matching policy:

```sapl
policy "stamp_tenant"
permit
    action.method == "GET";
    resource.path =~ "/api/.*";
obligation
    { "type": "tenant-header", "value": "demo-tenant" }
```

## Constraints

So far we have talked about permit and deny decisions. SAPL can do more. A decision can include constraints that the PEP must enforce. The obligation and advice contract was covered above in [The Deny Invariant](#the-deny-invariant). This section shows how to write policies with constraints, and how to implement the handlers that enforce them.

A policy with constraints looks like this.

```
policy "permit with logging"
permit
  action == "read-salary";
obligation {
             "type": "logAccess",
             "message": "Salary data accessed"
           }
advice     {
             "type": "notify",
             "channel": "audit"
           }
```

### Built-in Constraint Handlers

SAPL Spring Security ships with handlers for common scenarios.

#### `filterJsonContent`

`ContentFilteringProvider` filters or transforms properties within returned objects. You can blacken (replace with a marker character), delete, or replace specific JSON paths.

```
obligation {
             "type": "filterJsonContent",
             "actions": [
               { "type": "blacken", "path": "$.ssn" },
               { "type": "delete",  "path": "$.salary" }
             ]
           }
```

The full schema looks like this.

```json
{
  "type": "filterJsonContent",
  "conditions": [
    { "path": "$.field", "type": "==", "value": "..." }
  ],
  "actions": [
    { "path": "$.field", "type": "delete" },
    { "path": "$.field", "type": "blacken",
      "replacement": "X", "length": 4, "discloseLeft": 1, "discloseRight": 1 },
    { "path": "$.field", "type": "replace", "replacement": "REDACTED" }
  ]
}
```

The optional `conditions` array narrows which elements the actions apply to. Each condition has a JSONPath, a comparison type (`==`, `!=`, `>=`, `<=`, `>`, `<`, or `=~` for regex), and a value. A `=~` condition matches the whole text against a pattern in the [syntax of policies](../2_7_Expressions/#regular-expressions). A value longer than the text limit of 64 KiB, or one holding an unpaired surrogate, denies access, as neither keeping nor transforming it would be safe. A condition with an invalid or too large pattern denies access with an `AccessDeniedException` that names the reason. All conditions must match (AND-joined) for the actions to apply. Action types are `delete` (remove the node), `blacken` (obfuscate text with optional partial disclosure), and `replace` (substitute the value). The provider works on `Optional`, `List`, `Set`, `Mono`, `Flux`, arrays, and single objects.

#### `jsonContentFilterPredicate`

`ContentFilterPredicateProvider` filters elements out of collections based on a predicate. This is useful for age-gating or classification-based filtering.

```
policy "age-rating filter"
permit
  action == "list books";
obligation {
             "type": "jsonContentFilterPredicate",
             "conditions": [
               {
                 "path":  "$.ageRating",
                 "type":  "<=",
                 "value": time.timeBetween(subject.birthday, environment.currentDate, "years")
               }
             ]
           }
```

The policy reads the current date from the environment of the authorization subscription. The PEP sets no environment by default, so the application supplies the date in the annotation.

```java
@PreEnforce(
    subject     = "authentication.principal",
    action      = "'list books'",
    environment = "{ 'currentDate': T(java.time.LocalDate).now().toString() }"
)
public List<Book> listBooks() { ... }
```

This example uses SAPL's built-in `time.timeBetween` function to calculate the user's age from the principal's `birthday` and the current date, and filters out books with age ratings above that age. The schema accepts only `conditions`, with the same shape as in `filterJsonContent`. Elements that do not match all conditions are dropped from the collection.

#### Query Rewriting

`SqlQueryRewritingProvider` and `MongoDbQueryRewritingProvider` rewrite database queries to filter at the data layer. See [Query Rewriting](../6_12_QueryRewriting/) for details.

### Writing Custom Handlers

When the built-in handlers are not enough, you write your own. A constraint handler is a Spring bean that implements `ConstraintHandlerProvider`.

The interface is small.

```java
public interface ConstraintHandlerProvider {
    List<ScopedConstraintHandler> getConstraintHandlers(
        Value constraint, Set<SignalType> supportedSignals);
}
```

The PEP calls `getConstraintHandlers` for each constraint in a decision. Your provider inspects the constraint and decides whether it can handle it. If yes, return one or more `ScopedConstraintHandler` entries. Each entry bundles three things together.

- A `ConstraintHandler<T>`, which is the actual logic.
- The `SignalType` it should attach to.
- A priority (lower runs earlier among handlers on the same signal).

If no, return an empty list, and the PEP will ask other providers. If no provider claims a constraint that arrived as an obligation, the PEP denies access. If more than one provider claims the same constraint, the planner treats that as ambiguous and denies access.

A single obligation can drive several handlers across different lifecycle points. For example, an `auditAndStamp` obligation can return both a `DecisionSignal` runner that records the decision and an `HttpResponseSignal` consumer that adds an audit header to the response. The planner schedules each handler against its own signal independently. The bundle is all-or-nothing during admissibility checks. If any handler in the returned list is not well-formed (for example a mapper attached to a signal the calling PEP does not advertise), the entire claim is rejected.

There are three handler shapes, all under the sealed `ConstraintHandler<T>` interface.

| Shape | Signature | Use when |
|---|---|---|
| `Mapper<T>` | `T apply(T)` | You need to transform the value flowing through a value signal. Examples include redacting fields in `OutputSignal` or rewriting a SQL string in `SqlShimSignal`. |
| `Consumer<T>` | `void accept(T)` | You need a side effect that has access to the value but does not change it. Example: structured audit logging that records the return value. |
| `Runner` | `void run()` | You need a side effect that does not need a value. Examples include logging the decision or sending a notification. |

One subtle rule is worth knowing before you hit it. A `Mapper` may only be returned for an obligation, never for advice. If a constraint arrived as advice and your provider returns a `Mapper`, the planner replaces it with a synthetic failure runner during planning. The reasoning is that advice is allowed to fail silently. A value transformation that silently does not happen would leave the caller unable to tell whether the result was transformed or not, which is an unsafe contract. If you want a transformation to apply, the policy must mark the constraint as an obligation. `Consumer` and `Runner` handlers can be returned for either obligation or advice.

Here is a complete example that logs access attempts on every decision.

```java
@Component
public class LogAccessHandler implements ConstraintHandlerProvider {

    private static final Logger log = LoggerFactory.getLogger(LogAccessHandler.class);
    private static final String CONSTRAINT_TYPE = "logAccess";

    @Override
    public List<ScopedConstraintHandler> getConstraintHandlers(
            Value constraint, Set<SignalType> supportedSignals) {

        if (!ConstraintHandlerProvider.constraintIsOfType(constraint, CONSTRAINT_TYPE)) {
            return List.of();
        }

        var message = extractMessage(constraint);
        ConstraintHandler.Runner handler = () -> log.info(message);

        return List.of(new ScopedConstraintHandler(handler, DecisionSignal.SIGNAL_TYPE, 0));
    }

    private static String extractMessage(Value constraint) {
        if (constraint instanceof ObjectValue obj
                && obj.get("message") instanceof TextValue(String text)) {
            return text;
        }
        return "Access logged";
    }
}
```

Two things are worth pointing out.

First, the responsibility check uses the static helper `ConstraintHandlerProvider.constraintIsOfType(constraint, type)`, which checks whether the constraint is a JSON object with a `type` field matching the given string. This is the convention used by all built-in providers. You are free to use a different convention if it makes more sense for your obligations.

Second, the handler attaches to `DecisionSignal.SIGNAL_TYPE`. The PEP fires `DecisionSignal` once when the decision arrives, before the method runs. If you want to log on completion instead, attach to `CompleteSignal.SIGNAL_TYPE`. If you want to inspect the return value, attach to `OutputSignal.typeFor(SomeReturnType.class)` and use a `Consumer<SomeReturnType>` handler.

Spring auto-discovers any bean implementing `ConstraintHandlerProvider`. Just annotate with `@Component` and put it in a scanned package.

## Query Rewriting

Spring Data applications can filter results at the database with no changes to your repositories: apply `@PreEnforce` to the calling service method, and the policy attaches a `sql:queryRewriting` or `mongo:queryRewriting` obligation that the SAPL integration applies before the query reaches the driver. The SAPL Spring Boot starter wires this automatically for R2DBC repositories and reactive MongoDB.

See [Query Rewriting](../6_12_QueryRewriting/) for the obligation format, the shared semantics, worked examples, and the per-backend opt-out properties.

## Configuration

SAPL Spring Security is configured through `application.properties` or `application.yml`. The properties control which PDP to use and how it behaves, plus a few cross-cutting toggles for method security, JWT injection, and query rewriting.

Where Spring Boot builds the JSON mapper of the application, SAPL raises two of its Jackson limits so that the mapper reads and writes every value a policy can handle: values nested 500 levels deep and numbers of up to 1010 characters. An application can replace this by its own bean named `saplValueModelJsonLimits`.

### Embedded PDP

The embedded PDP runs inside your application. Policies are loaded from bundled resources or a filesystem directory.

```properties
io.sapl.pdp.embedded.enabled=true
io.sapl.pdp.embedded.pdpConfigType=RESOURCES
io.sapl.pdp.embedded.policiesPath=/policies
io.sapl.pdp.embedded.configPath=/policies
```

The full property list.

| Property | Default | Description |
|---|---|---|
| `io.sapl.pdp.embedded.enabled` | `true` | Enable or disable the embedded PDP. An enabled remote PDP turns the embedded PDP off. |
| `io.sapl.pdp.embedded.pdpConfigType` | `RESOURCES` | Source of policies and configuration. See [PDP Data Sources](#pdp-data-sources) below. |
| `io.sapl.pdp.embedded.policiesPath` | `/policies` | Directory containing `.sapl` policy files. |
| `io.sapl.pdp.embedded.configPath` | `/policies` | Directory containing the `pdp.json` configuration file. |
| `io.sapl.pdp.embedded.functionCacheSize` | `10000` | Maximum number of cached pure-function results. SAPL functions are side-effect-free, so the PDP caches results across evaluations using a Window-TinyLFU policy. Set to `0` to disable caching. |
| `io.sapl.pdp.embedded.attributeRepository.capacity` | `1024` | Maximum number of published transactions that may wait in an attribute repository instance to be applied. A transaction published while this many wait is rejected. Must be at least `1`. |
| `io.sapl.pdp.embedded.attributeRepositories.*` | | The attribute repository instances of the embedded PDP, with the same properties as in SAPL Node, see [Attribute Repositories](../7_2_Configuration/#attribute-repositories). Without them the PDP has the instance `volatile`, which keeps its values in memory and takes a value of at most 1 MiB, counted in bytes of UTF-8. `instances.volatile.max-value-bytes` sets another limit. An instance on PostgreSQL, MongoDB or Redis needs the module `attribute-repository-postgres`, `attribute-repository-mongo` or `attribute-repository-redis` as a dependency of the application. Invalid settings stop the start. An application that provides its own `AttributeRepositoryRegistry` bean replaces these instances. |
| `io.sapl.pdp.embedded.metricsEnabled` | `false` | Record PDP decision metrics for Prometheus through Micrometer. |
| `io.sapl.pdp.embedded.printTrace` | `false` | Log the full JSON evaluation trace on each decision. Verbose, for debugging. |
| `io.sapl.pdp.embedded.printJsonReport` | `false` | Log the JSON decision report on each decision. |
| `io.sapl.pdp.embedded.printTextReport` | `false` | Log a human-readable decision report on each decision. |
| `io.sapl.pdp.embedded.printSubscriptionEvents` | `false` | Log new authorization subscriptions. |
| `io.sapl.pdp.embedded.printUnsubscriptionEvents` | `false` | Log ended authorization subscriptions. |
| `io.sapl.pdp.embedded.prettyPrintReports` | `false` | Pretty-print JSON in logged traces and reports. |

#### PDP Data Sources

The `pdpConfigType` property selects where policies come from.

| Value | Behavior |
|---|---|
| `RESOURCES` | Loads from the classpath. Bundled in your JAR, fixed at build time. Convenient for development. |
| `DIRECTORY` | Loads from a filesystem directory and watches for changes. Updates apply to live subscriptions. |
| `MULTI_DIRECTORY` | Loads multiple subdirectories from a base directory. Each subdirectory name becomes a `pdpId` for multi-tenant routing. |
| `BUNDLES` | Loads `.saplbundle` files from a directory. Each bundle filename (without extension) becomes a `pdpId`. |
| `REMOTE_BUNDLES` | Fetches `.saplbundle` files from a remote HTTP server. Supports polling and long-poll change detection. |

For development, `RESOURCES` is convenient because policies travel with the JAR. For production with dynamic policy updates, use `DIRECTORY` and point to a directory that can be updated without redeployment. For multi-tenant deployments, the `MULTI_DIRECTORY`, `BUNDLES`, and `REMOTE_BUNDLES` source types create one `pdpId` per subdirectory or bundle.

#### Bundle Security

When using `BUNDLES` or `REMOTE_BUNDLES`, you can configure signature verification so tampered bundles are rejected at load time. The defaults are conservative. If you set a public key, all bundles must be signed and verify against that key. If you do not set a key, you must explicitly enable unsigned acceptance with `allow-unsigned=true`. Otherwise startup fails.

| Property | Default | Description |
|---|---|---|
| `io.sapl.pdp.embedded.bundleSecurity.publicKeyPath` | none | Path to an Ed25519 public key file. |
| `io.sapl.pdp.embedded.bundleSecurity.publicKey` | none | Base64-encoded Ed25519 public key. Alternative to `publicKeyPath` for containerized deployments. |
| `io.sapl.pdp.embedded.bundleSecurity.allowUnsigned` | `false` | Accept unsigned bundles. Use only in development. |
| `io.sapl.pdp.embedded.bundleSecurity.unsignedTenants` | empty | List of tenant identifiers that may load unsigned bundles without the global `allowUnsigned` flag. |
| `io.sapl.pdp.embedded.bundleSecurity.keys.<key-id>` | empty map | Named key catalogue mapping key identifiers to Base64-encoded Ed25519 public keys. |
| `io.sapl.pdp.embedded.bundleSecurity.tenants.<pdpId>` | empty map | Per-tenant key binding. Maps a tenant identifier to a list of trusted key identifiers from the catalogue. |

#### Sealed Bundle Secrets

An embedded PDP can unseal bundle secrets with one or more X25519 recipient
private keys:

```yaml
io:
  sapl:
    pdp:
      embedded:
        secrets:
          privateKeyPaths:
            - /run/secrets/bundle-recipient-current.jwk
            - /run/secrets/bundle-recipient-previous.jwk
          acceptUnencrypted: false
```

| Property | Default | Description |
|---|---|---|
| `io.sapl.pdp.embedded.secrets.privateKeyPaths` | empty | Paths to all accepted X25519 private JWKs. |
| `io.sapl.pdp.embedded.secrets.privateKeys` | empty | Inline private JWKs added to the accepted keyring. Prefer file-based secrets in production. |
| `io.sapl.pdp.embedded.secrets.acceptUnencrypted` | `false` | Accept cleartext bundle secrets. Keep disabled outside trusted development environments. |

Every key must contain private X25519 material and have a unique, non-blank
`kid`. Every sealed leaf is routed only to the key named by its JWE header. To
rotate a recipient, add the new private key beside the previous key and restart
the application. The publisher can then reseal bundles one by one. Remove the
previous key only after all configured bundles name the new recipient, then
restart again. An invalid or unknown-recipient update does not replace the
last-good configuration.

#### Remote Bundle Fetching

When `pdpConfigType=REMOTE_BUNDLES`, bundles are fetched from a remote HTTP server. Change detection uses HTTP conditional requests (ETag and `If-None-Match`).

| Property | Default | Description |
|---|---|---|
| `io.sapl.pdp.embedded.remoteBundles.baseUrl` | none | Base URL of the bundle server. Bundles are fetched as `{baseUrl}/{pdpId}`. |
| `io.sapl.pdp.embedded.remoteBundles.pdpIds` | empty | List of PDP identifiers to fetch bundles for. |
| `io.sapl.pdp.embedded.remoteBundles.mode` | `POLLING` | `POLLING` for interval-based or `LONG_POLL` for long-poll change detection. |
| `io.sapl.pdp.embedded.remoteBundles.pollInterval` | `PT5S` | Default polling interval. |
| `io.sapl.pdp.embedded.remoteBundles.longPollTimeout` | `PT30S` | Server hold timeout for long-poll mode. |
| `io.sapl.pdp.embedded.remoteBundles.authHeaderName` | none | HTTP header name for authentication (such as `Authorization`). |
| `io.sapl.pdp.embedded.remoteBundles.authHeaderValue` | none | HTTP header value for authentication (such as `Bearer <token>`). |
| `io.sapl.pdp.embedded.remoteBundles.allowInsecureTransport` | `false` | Permit configured auth headers over plaintext HTTP. Use only on trusted local or proxied hops. |
| `io.sapl.pdp.embedded.remoteBundles.followRedirects` | `true` | Follow HTTP 3xx redirects. |
| `io.sapl.pdp.embedded.remoteBundles.pdpIdPollIntervals.<id>` | empty | Per-`pdpId` poll interval overrides. |
| `io.sapl.pdp.embedded.remoteBundles.firstBackoff` | `PT0.5S` | Initial backoff after a fetch failure. |
| `io.sapl.pdp.embedded.remoteBundles.maxBackoff` | `PT5S` | Maximum backoff after repeated failures. |

### Remote PDP

The remote PDP connects to an external PDP server such as SAPL Node. By default the starter uses RSocket over TCP with TLS on port `7000`. Set `host` to the hostname without a URL scheme or port.

```properties
io.sapl.pdp.remote.enabled=true
io.sapl.pdp.remote.host=pdp.example.org
io.sapl.pdp.remote.bearer-token=your-token
```

RSocket uses the SAPL binary format and falls back to protobuf if the server does not support it. The `format` property pins the client to one format, and `connections` sets the size of its connection pool.

For a local PDP, set `socket-path` instead of `host` and `port`. A Unix domain socket uses plaintext by default and needs no insecure transport opt-in.

```properties
io.sapl.pdp.remote.enabled=true
io.sapl.pdp.remote.socket-path=/var/run/sapl-pdp.sock
io.sapl.pdp.remote.bearer-token=your-token
```

An explicit `io.sapl.pdp.remote.tls` setting applies to either RSocket endpoint. Set it to `true` for TLS on a Unix domain socket. For plaintext TCP in local development, set both `io.sapl.pdp.remote.tls=false` and `io.sapl.pdp.remote.allow-insecure-transport=true`.

For HTTP or HTTPS, set `io.sapl.pdp.remote.type=http` and supply the full URL as `host`. Use HTTP if the PDP needs the caller's token on each request. Choose one authentication method.

```properties
io.sapl.pdp.remote.enabled=true
io.sapl.pdp.remote.type=http
io.sapl.pdp.remote.host=https://pdp.example.org:8443

# Bearer token authentication (SAPL API key or static JWT)
io.sapl.pdp.remote.bearer-token=your-token

# Or OAuth2 client_credentials grant (Spring mints and refreshes the JWT)
# io.sapl.pdp.remote.oauth2.client-registration-id=sapl-pdp

# Or token relay (forward the caller's bearer token, HTTP only)
# io.sapl.pdp.remote.token-relay=true

# Or basic authentication, the weakest option
# io.sapl.pdp.remote.key=myapp
# io.sapl.pdp.remote.secret=secret123
```

#### Trusting the server certificate

By default the client trusts the certificates the JVM trusts. A server whose certificate comes from a private CA, or is self-signed, is trusted through a Spring SSL bundle. The bundle applies to both transports and turns on TLS for RSocket:

```yaml
io.sapl.pdp.remote:
  enabled: true
  type: http
  host: https://pdp.internal:8443
  bearer-token: your-token
  ssl-bundle: sapl-pdp

spring.ssl.bundle.pem.sapl-pdp:
  truststore.certificate: file:/etc/myapp/sapl-pdp-ca.pem
```

`ignore-certificates` switches the certificate check off and is meant for local development only. It cannot be combined with `ssl-bundle`.

#### Retries and timeouts

When the server cannot be reached, the client waits before it tries again. The wait starts at `first-backoff` and grows with each further failure up to `max-backoff`. Set both delays together, each between 1 and 2147483647 ms. The first delay can exceed the default maximum as long as it does not exceed the configured maximum. A connection that does not open, or a first decision that does not arrive, within `timeout` yields `INDETERMINATE`. By default HTTP waits 1 s to 60 s, RSocket 500 ms to 60 s, and both time out after 5 s.

#### Authentication methods

| Method | HTTP | RSocket | Properties |
|---|---|---|---|
| Bearer token (SAPL API key or static JWT) | yes | yes | `bearer-token` |
| OAuth2 `client_credentials` (managed JWT lifecycle) | yes | yes | `oauth2.client-registration-id` |
| Token relay (forward caller's JWT per request) | yes | no (by design) | `token-relay=true` |
| Basic (weakest, the secret travels with every request) | yes | yes | `key` + `secret` |

The starter requires one of these methods and refuses to start without credentials.

OAuth2 `client_credentials` requires `spring-boot-starter-security-oauth2-client` on the classpath and a Spring Security OAuth2 client registration. The starter resolves the registration through Spring's `ReactiveClientRegistrationRepository`, so consumers configure both blocks in tandem:

```yaml
io.sapl.pdp.remote:
  enabled: true
  host: pdp.example.org
  oauth2:
    client-registration-id: sapl-pdp

spring.security.oauth2.client:
  registration.sapl-pdp:
    provider: keycloak
    client-id: sapl-pdp-client
    client-secret: ...
    authorization-grant-type: client_credentials
  provider.keycloak:
    issuer-uri: https://idp.example.org/realms/sapl
```

The token is cached and refreshed by Spring's `OAuth2AuthorizedClientManager`. On the RSocket transport, each (re)connect mints a fresh BEARER setup-frame metadata payload from the current token. When the SAPL Node disposes the connection on JWT `exp`, the client reconnects with a freshly issued token. End-to-end this is transparent to the consumer's controllers.

#### Property reference

| Property | Default | Description |
|---|---|---|
| `io.sapl.pdp.remote.enabled` | `false` | Enable or disable the remote PDP. |
| `io.sapl.pdp.remote.type` | `rsocket` | Use `rsocket` for RSocket or `http` for HTTP and HTTPS. |
| `io.sapl.pdp.remote.host` | empty | Hostname for RSocket. A value containing `://` requires `type=http`. |
| `io.sapl.pdp.remote.port` | `7000` | TCP port. Used only when `type=rsocket`. |
| `io.sapl.pdp.remote.socket-path` | empty | Unix domain socket path for RSocket instead of a TCP host and port. |
| `io.sapl.pdp.remote.tls` | `true` over TCP, `false` over a Unix domain socket | An explicit value overrides either RSocket default. HTTP uses TLS when the host URL starts with `https://`. |
| `io.sapl.pdp.remote.connections` | `1` | Number of RSocket connections to the server, at least 1. Requests go to the connection with the fewest in flight, and a lost connection is reopened in the background while the others serve. Used only when `type=rsocket`. |
| `io.sapl.pdp.remote.format` | `auto` | Data format of the RSocket payloads. `auto` speaks the SAPL binary format and falls back to protobuf for a server that does not speak it. `binary` speaks the SAPL binary format only, and a server that refuses it yields `INDETERMINATE` decisions. `protobuf` speaks protobuf only. Used only when `type=rsocket`. See [Data Formats](../6_1_HTTPApi/#data-formats). |
| `io.sapl.pdp.remote.keep-alive` | `20s` | RSocket KEEPALIVE frame interval. Used only when `type=rsocket`. |
| `io.sapl.pdp.remote.max-life-time` | `90s` | Maximum time without an inbound KEEPALIVE before the connection is considered dead. Used only when `type=rsocket`. |
| `io.sapl.pdp.remote.key` | empty | Username for basic authentication. |
| `io.sapl.pdp.remote.secret` | empty | Password for basic authentication. |
| `io.sapl.pdp.remote.bearer-token` | empty | Bearer token for token authentication. Carries either a SAPL API key (`sapl_*`) or a static JWT. Renamed from `api-key` in 4.1.0; the old name no longer binds. |
| `io.sapl.pdp.remote.token-relay` | `false` | Forward the caller's JWT on each PDP request. Mutually exclusive with `key`/`secret`, `bearer-token`, and `oauth2.client-registration-id`. Supported only on the HTTP transport. RSocket authenticates once at connection setup and cannot relay per-request user credentials. |
| `io.sapl.pdp.remote.oauth2.client-registration-id` | empty | Spring Security OAuth2 client registration ID. Enables the `client_credentials` grant on both transports. Mutually exclusive with `key`/`secret`, `bearer-token`, and `token-relay`. |
| `io.sapl.pdp.remote.oauth2.principal-name` | empty (defaults to `client-registration-id`) | Principal name used as cache key in Spring's `OAuth2AuthorizedClientManager`. Override only when you need distinct cached clients for the same registration. |
| `io.sapl.pdp.remote.ignore-certificates` | `false` | Skip TLS certificate validation. Not for production. Cannot be combined with `ssl-bundle`. |
| `io.sapl.pdp.remote.ssl-bundle` | empty | Name of a Spring SSL bundle (`spring.ssl.bundle.*`) whose trust material verifies the server certificate. Applies to both transports and turns on TLS for RSocket. The HTTP transport needs an `https://` host. An unknown bundle fails the start. |
| `io.sapl.pdp.remote.first-backoff` | transport default | Wait before the first retry after a failure. Set together with `max-backoff`. |
| `io.sapl.pdp.remote.max-backoff` | transport default | Longest wait between retries. At least `first-backoff`. |
| `io.sapl.pdp.remote.timeout` | `5s` | How long the client waits for a connection and the first decision before it decides `INDETERMINATE`. |
| `io.sapl.pdp.remote.allow-insecure-transport` | `false` | Required for `http://` or plaintext RSocket over TCP (`tls=false`). This setting alone does not disable TLS. Without TLS, others on the network can read subscriptions, decisions and credentials and forge decisions. The client logs a warning at startup. Unix domain sockets need no opt-in. For development only. |
| `io.sapl.pdp.remote.seal-to` | empty | JWK file with the X25519 public key of the PDP. When set, the secrets of each subscription are sealed to this key before they are sent, so only the PDP can read them. Every secret is sealed, also a text that already is an `ENC[...]` token. A file that cannot be read or holds no usable key fails the start with an error that names this property. |
| `io.sapl.pdp.remote.use-plaintext-subscription-secrets` | `false` | Send all subscription secrets unchanged and log a warning at startup. Enabling this property together with `seal-to` prevents startup. |

You must configure exactly one authentication mechanism. Token relay is useful when each request to the PDP should carry the caller's identity, so the PDP can apply its own user-aware policies. The RSocket transport authenticates once at connection setup, so a single connection is bound to a single identity for its lifetime. Use `oauth2.client-registration-id` for managed service-account JWTs over RSocket.

#### Secrets of Subscriptions

A subscription holds secrets when its annotation sets `secrets`, or when [JWT token injection](#jwt-token-injection) is on. The remote PDP client never looks into the secrets and takes everything in them as clear text.

| Configuration | Secrets of a subscription |
|---|---|
| `seal-to` | Sealed to the public key of the PDP before they are sent, so only the PDP can read them. |
| neither property | The request fails with an exception before anything is sent. The protected method is not called. |
| `use-plaintext-subscription-secrets=true` | Sends every value unchanged. Without TLS everyone on the network path can read the secrets. A proxy or load balancer that terminates TLS can also read and log them. |

Setting `seal-to` together with `use-plaintext-subscription-secrets=true` prevents application startup. With neither setting, the client can send subscriptions without secrets. For a request with secrets it throws an `IllegalStateException` naming both properties before the PDP can make a decision.

SAPL Node requires sealed secrets by default. To use plaintext, also set `io.sapl.node.usePlaintextSubscriptionSecrets=true` on the node. It then passes every value to policy information points unchanged, including valid `ENC[...]` tokens.

#### Client Resilience

The remote PDP client treats every transport problem as an operational condition, never as a policy outcome, and never lets one surface as an exception. A connection drop, timeout, or decode error fails closed to `INDETERMINATE`, which the PEP enforces as a denial, so a transient PDP outage can never accidentally grant access.

One-shot requests (`decideOnce`, `multiDecideAllOnce`) fail closed to `INDETERMINATE` immediately, with no retry, and never throw. The returned `Mono` always completes with a decision. In steady state the connection is warm, so only a cold or dropped connection fails closed.

Subscriptions (the streaming `decide`, `multiDecide`, and `decideAll`) never terminate on a transport problem or on a server-side stream completion. The returned `Flux` never signals `onError` for a transport condition. Either condition emits one `INDETERMINATE` and then reconnects with bounded exponential backoff, indefinitely. Consecutive identical decisions are de-duplicated, so an outage yields a single `INDETERMINATE`, not a flood. A subscription ends only when the consumer cancels it or the client shuts down. This contract holds identically across the HTTP transport (`RemoteHttpPolicyDecisionPoint`) and the RSocket transport, and across every SAPL PEP client.

### Method Security Properties

| Property | Default | Description |
|---|---|---|
| `io.sapl.method-security.adjust-transaction-order` | `true` | Reorder the `TransactionInterceptor` so the transaction wraps SAPL enforcement. Set to `false` if you have explicit AOP order requirements. See [Transaction Integration](#transaction-integration). |
| `io.sapl.method-security.r2dbc-shim.enabled` | `true` | Wrap `DatabaseClient` for R2DBC query rewriting. Set to `false` to disable the shim. See [Disabling the Shim per Engine](#disabling-the-shim-per-engine). |
| `io.sapl.method-security.mongo-shim.enabled` | `true` | Wrap `ReactiveMongoTemplate` for MongoDB query rewriting. Set to `false` to disable the shim. See [Disabling the Shim per Engine](#disabling-the-shim-per-engine). |

### JWT Token Injection

When your application is an OAuth2 resource server using Spring Security's JWT support, SAPL can automatically inject the bearer token into authorization subscription secrets. This allows the JWT PIP to validate tokens and extract claims in policies through `<jwt.token>`.

This is opt-in for a reason. Passing a bearer token across the PEP and PDP boundary is a deliberate security trade-off. The token is placed into `subscriptionSecrets`, which is never exposed to policy evaluation, never appears in logs or `toString()` output, and is only accessible to PIPs through the `AttributeAccessContext`. It does cross a trust boundary, so it requires explicit activation.

```properties
io.sapl.jwt.inject-token=true
io.sapl.jwt.secrets-key=jwt
```

| Property | Default | Description |
|---|---|---|
| `io.sapl.jwt.inject-token` | `false` | Inject the raw encoded JWT from `JwtAuthenticationToken` into subscription secrets. |
| `io.sapl.jwt.secrets-key` | `jwt` | Key name in subscription secrets. Must match the `secretsKey` configured in the JWT PIP section of `pdp.json`. |

The auto-configuration activates only when both conditions are met.

1. `io.sapl.jwt.inject-token=true` is set.
2. `spring-security-oauth2-resource-server` is on the classpath, providing `JwtAuthenticationToken`.

Once enabled, every authorization subscription built from `@PreEnforce` or `@PostEnforce` will automatically include the bearer token in its secrets when the authenticated principal is a `JwtAuthenticationToken`. For other authentication types, no token is injected.

If the annotation also specifies an explicit `secrets` SpEL expression, the SpEL expression takes precedence and the auto-injected token is not used.

With a [remote PDP](#remote-pdp), an injected JWT counts as a subscription secret. Set `io.sapl.pdp.remote.seal-to` to seal the token for the PDP or `io.sapl.pdp.remote.use-plaintext-subscription-secrets=true` to send it unchanged. With neither setting, the call fails before the client sends the request. See [Secrets of Subscriptions](#secrets-of-subscriptions).

Policies can then validate and inspect the token through the JWT PIP.

```
policy "require valid token with admin scope"
permit
    <jwt.token>.valid;
    "admin" in <jwt.token>.scopeArray;
```

`scopeArray` holds the scope names of the token as an array, whether the token carries them as a text or an array in its `scope` claim, or in its `scp` claim if it has no `scope`. It is also filled for an expired or untrusted token, so test `<jwt.token>.valid` as well.

The corresponding `pdp.json` configures the JWT PIP with public key resolution.

```json
{
  "variables": {
    "jwt": {
      "secretsKey": "jwt",
      "publicKeyServer": {
        "url": "https://auth-server:9000/public-key/{kid}",
        "method": "GET",
        "keyCachingTtlMillis": 300000
      }
    }
  }
}
```

Always use an `https` URI for the public key server. Keys fetched over plain `http` can be substituted by a network attacker, who could then forge tokens the PIP would accept as trusted. TLS authenticates the key server and protects the keys in transit.

### Subject Field Stripping

When no explicit `subject` expression is provided in `@PreEnforce` or `@PostEnforce`, SAPL serializes the full `Authentication` object as the subject. To prevent accidental credential leakage, the following fields are automatically stripped from the default subject serialization.

| Field | Description |
|---|---|
| `credentials` | Removed from the root authentication object. |
| `token.tokenValue` | Raw encoded token removed from the token object (such as a JWT bearer token). |
| `principal.password` | Password removed from the principal object. |
| `principal.tokenValue` | Raw encoded token removed from the principal object. |

Stripping applies only to the default subject construction. If you provide an explicit `subject` SpEL expression, no stripping occurs. You are responsible for excluding sensitive fields.

## Health Indicator

When Spring Boot Actuator is on the classpath and the embedded PDP is enabled, SAPL automatically registers a health indicator at `/actuator/health`. It reports the operational status of all configured PDP instances.

The mapping from PDP states to overall health.

| PDP State | Health Status | Meaning |
|---|---|---|
| All `LOADED` | `UP` | All PDPs have successfully compiled their policies. |
| Any `STALE` | `UP` (with warning) | A configuration update failed (a policy that did not compile, or a source-reported error such as an invalid signature or a malformed bundle), but the PDP is still serving the previous valid configuration. |
| Any `AWAITING_PLUGINS` | `DOWN` | A configuration was accepted but is not yet compiled because the plugins have not been delivered yet. This is normally a brief startup state. |
| Any `ERROR` or no PDPs | `DOWN` | A PDP has no valid configuration and is returning `INDETERMINATE` decisions. |

Each PDP's details include the configuration ID, combining algorithm, document count, timestamps for the last successful and failed loads, and `lastError`, a human-readable reason for the last failed load (a compile error or a source-reported configuration error). This information appears in the health endpoint response under the `sapl` component.

No additional configuration is needed. The health indicator is active whenever `spring-boot-starter-actuator` is a dependency and `io.sapl.pdp.embedded.enabled` is `true` (the default).

## Common Questions

**How does this differ from `@PreAuthorize`?**

Spring's `@PreAuthorize` evaluates a SpEL expression at runtime. The logic lives in your Java code. SAPL evaluates external policy files, so the logic is separate from your code. This matters when policies change frequently, when non-developers need to review rules, or when the same policies apply across multiple applications.

**What is the performance impact?**

Each authorization check calls the PDP. With an embedded PDP, this is an in-memory call, typically sub-millisecond. With a remote PDP, there is network latency. The PDP caches policy evaluation, so repeated similar requests are fast. For most applications, the overhead is negligible compared to database or network I/O.

**Can I use SAPL alongside `@PreAuthorize`?**

On different methods, yes. On the same method, no. SAPL annotations and Spring Security annotations cannot be combined on a single method.

**What happens if the PDP is unavailable?**

With an embedded PDP, this is not an issue since it is part of your application. With a remote PDP, you configure the behavior such as deny by default, permit by default, or use cached decisions. The safe default is deny.

**Where do policy files go?**

By default, `src/main/resources/policies/`. The embedded PDP loads from this path when `pdpConfigType=RESOURCES`. If you use `DIRECTORY`, specify an absolute path and the PDP will watch for changes.

## Troubleshooting

| Symptom | Likely Cause | Fix |
|---|---|---|
| `AccessDeniedException` despite PERMIT | Unhandled obligation | Check that a constraint handler's responsibility check matches the obligation's `type`. |
| Handler not firing | Missing `@Component` | Ensure the handler class is annotated with `@Component` and lives in a scanned package. |
| All decisions are DENY or INDETERMINATE | PDP unreachable or misconfigured | Verify `io.sapl.pdp.embedded.enabled` or remote PDP connection settings. |
| `ClassCastException` on return-value transformation | Return type not Jackson-serializable | Add Jackson annotations or ensure the class follows JavaBean conventions. |
| `@PostEnforce` not seeing `returnObject` | Method returns void | `@PostEnforce` requires a non-void return value to build the subscription. |
| Obligation handler runs but access still denied | Handler threw an exception | Check logs for handler errors. Any obligation handler failure results in denial. |
| Transaction not rolling back on denial | Custom transaction order | Verify `io.sapl.method-security.adjust-transaction-order` is not disabled. See [Transaction Integration](#transaction-integration). |
| Query manipulation obligation present but query was not rewritten | Shim disabled or driver bean not wrapped | Confirm `io.sapl.method-security.r2dbc-shim.enabled` (or `mongo-shim.enabled`) is `true`. The corresponding starter (`spring-data-r2dbc` or `spring-data-mongodb` reactive) must also be on the classpath for the auto-configuration to register the `BeanPostProcessor`. |

## Next Steps

The best way to learn is to try it. Start with method security on one or two endpoints. Write simple permit and deny policies. Once that works, add an obligation to see how constraints work, then a query rewriting obligation to see how the shim transparently filters at the database layer.

For more details.

- [SAPL Documentation](https://sapl.io/docs) for the policy language reference.
- [sapl-demos](https://github.com/heutelbeck/sapl-demos) for example applications.
