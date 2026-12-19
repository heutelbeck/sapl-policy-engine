---
layout: default
title: Authorization Subscriptions
parent: The SAPL Policy Language
nav_order: 101
---


## Authorization Subscriptions

A SAPL authorization subscription is a JSON object, i.e., a set of name/value pairs or *attributes*.

An authorization subscription consists of these **required fields**:
- **subject**: Who is making the request (user, system, service)
- **action**: What operation is being attempted (read, write, delete, etc.)
- **resource**: What is being accessed (document, record, API resource, etc.)

And these **optional fields**:
- **environment**: Additional contextual information (time, location, IP address, etc.)
- **secrets**: Sensitive data (API keys, tokens, credentials) needed by Policy Information Points

---

*Introduction: Sample Authorization Subscription*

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
    "patientId": 123,
    "department": "cardiology"
  },
  "environment": {
    "timestamp": "2025-10-06T14:30:00Z"
  }
}
```

This authorization subscription expresses the intent of Dr. Alice, a doctor from the cardiology department, to read patient record #123, which belongs to the cardiology department. Notice how each field provides attributes that policies can check: `subject.role`, `subject.department`, `resource.type`, and `resource.department`. Also note that `patientId` is a number, not a string. Subscriptions can use any JSON value type.

The PEP constructs this JSON object from the application context and sends it to the PDP, which evaluates it against all applicable policies to produce an authorization decision.

### The Secrets Field

Policy Information Points (PIPs) often need credentials to access external data sources during policy evaluation. For example, a PIP may need an API key to query a patient database, or a token to call an external risk-scoring service. These credentials are sensitive and must be handled with care:

- They must **never appear in policies**. Hardcoding credentials in policy text is a security risk and makes credential rotation impossible.
- They must **never appear in logs or decision output**. SAPL prints only the names of secrets, with every value as `REDACTED`, also a sealed one.
- They must be **available to PIPs at evaluation time**. Without credentials, PIPs cannot fetch the attributes policies need.

The `secrets` field solves this by providing a **secure side-channel** for passing credentials to PIPs without exposing them in policies, logs, or authorization decisions.

SAPL supports two complementary channels for providing secrets:

**Subscription-level secrets** are sent by the PEP as part of each authorization subscription. This is useful when credentials are specific to the current request context, such as an OAuth token that the calling user already possesses:

```json
{
  "subject":  "alice",
  "action":   "read",
  "resource": "patient_record",
  "secrets": {
    "oauth_token": "eyJhbGciOiJSUzI1..."
  }
}
```

SAPL Node accepts subscription-level secrets only sealed for its key, unless the operator switches it to plaintext mode with `io.sapl.node.usePlaintextSubscriptionSecrets`. Seal them with `sapl secrets seal` and the public key of the node:

```shell
sapl secrets seal --seal-to pdp.pub.jwk < secrets.json
```

Every value becomes an `ENC[...]` token, while the names and the nesting stay readable:

```json
{
  "secrets": {
    "oauth_token": "ENC[eyJhbGciOiJFQ0RILUVTIiwiZW5jIjoiQTI1NkdDTSIs...]"
  }
}
```

The node unseals the secrets before the PDP decides, so policy information points read the values in clear text. By default every value of the secrets must be sealed and unseal with the keys of the node, otherwise the subscription is refused, over HTTP with `400`. In plaintext mode the node passes the secrets to the policy information points as they arrive and does not look into them. Sealing keeps the secrets from being read on the way to the node, also by someone who reads the traffic behind a proxy that ends TLS. It does not keep the decisions from being forged: that needs TLS up to the node. A policy information point should never send a secret to a destination taken from the subscription, since a client could pair a sealed secret it cannot read with a destination of its own.

The remote PDP clients of the [Java API](../6_2_JavaApi/#remote-pdp-client), of the [Spring Boot starter](../6_3_Spring/#secrets-of-subscriptions) and of the `sapl` commands with [`--remote`](../7_1_GettingStarted/#remote-mode) seal the secrets themselves when they are given the public key of the node. They take everything in the secrets as clear text and seal it, also a text that already is an `ENC[...]` token, so they are handed clear text. Without the key they refuse to send a subscription that holds secrets, unless they are switched to plaintext mode, which sends the secrets as given. A client that is given both the key and plaintext mode refuses the configuration.

**PDP-level secrets** are configured centrally in the [PDP configuration](../2_2_PDPConfiguration/#secrets). This is the right choice for infrastructure credentials shared across all evaluations, such as database connection strings or API keys for external services. PDP-level secrets are configured once and automatically available to all PIPs during evaluation.

Both channels are available to PIPs via the `AttributeAccessContext`, and PIPs can use whichever is appropriate for their use case.

### Best Practice: Domain-Driven Authorization

The authorization subscription above uses **business domain language**: `action: "read"` and `resource.type: "patient_record"`. This follows Domain-Driven Design principles: policies should speak your business's ubiquitous language, not implementation details like HTTP verbs or URLs.

In practice, a PEP in a REST API would translate infrastructure operations into domain concepts before requesting authorization:

```
GET /api/patients/123  becomes  {action: "read", resource: {type: "patient_record", patientId: 123}}
```

This keeps policies independent of technology choices. The same policies work whether you use REST, GraphQL, gRPC, or direct database access.

#### Quick Start vs. Production

While you can use **technical subscriptions** (`action: "HTTP:GET"`, `resource: "https://..."`) for rapid prototyping, **domain-driven subscriptions** are strongly recommended for production systems. Domain-driven subscriptions offer several advantages:

- **Decoupled from infrastructure**: Technical subscriptions lead to technical policies. If your subscription uses `action: "HTTP:GET"`, your policies must check `action == "HTTP:GET"`. Change from REST to GraphQL? All policies break. Domain subscriptions decouple policies from infrastructure.
- **Readable by non-technical stakeholders**: Domain policies like `action == "read"` can be reviewed by compliance officers and business analysts. Technical policies like `action =~ "^(GET|POST).*"` cannot.
- **Testable as business rules**: Tests express business intent rather than technical details. Compare: "Can cardiologists read cardiology records?" vs. "Does GET /api/patients/123 with header X-Role:cardiologist return 200?"
- **Technology-independent**: The same policies work across REST APIs, GraphQL endpoints, gRPC services, message queues, or direct database access. Migrate infrastructure without touching policies.

For example, compare these two equivalent policies:

```sapl
policy "allow GET on patient API"
permit action =~ "^GET" & resource =~ "^https://medical\\.org/api/patients/.*";
```

```sapl
policy "allow reading patient records"
permit action == "read" & resource.type == "patient_record";
```

The domain-driven variant communicates intent to domain stakeholders such as compliance officers. Use technical subscriptions for rapid prototyping but migrate to domain-driven subscriptions before production deployment.

#### Default Subscriptions Are PEP-Specific

When you do not set the subscription fields explicitly, each PEP fills them from its framework context, and the resulting shape is **not the same across PEPs**, in structure and in field names alike.

- Even within the Spring integration the two PEP styles differ. Method security (`@PreEnforce` / `@PostEnforce` / `@StreamEnforce`) nests the data as `action.http` / `action.java` and `resource.http` / `resource.java`; the HTTP filter PEP (`saplHttp()`) places the serialized request flat on both `action` and `resource` (so `action.method`, `resource.path`, `resource.host`).
- Across PEPs the same concept lands under different keys. The HTTP verb is `action.method` in some integrations and `action.httpMethod` in others; the invoked method or handler name appears as `action.handler`, `action.view`, `action.endpoint`, or `action.java.name`; route parameters are `resource.params`, `resource.view_args`, or `resource.kwargs`.
- The authenticated principal has no common shape, and roles in particular live in different places (`subject.roles`, `subject.authorities[].authority`, `subject.realm_access.roles`, or nowhere by default). A policy that checks roles against a default subject is therefore tied to one PEP.

This is the strongest practical reason to prefer the explicit, domain-driven subscriptions described above. An explicit `subject` / `action` / `resource` that you control is portable across PEPs and stable across infrastructure changes, whereas a policy written against a PEP's default shape is specific to that PEP. For the exact default shape your integration emits, see its PEP documentation page.
