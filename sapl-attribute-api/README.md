# SAPL Attribute API

The Attribute API changes and reads the attribute values of the attribute repository of an application with a PDP. Policies read these values like any other attribute. A value is put with an optional time to live, removed, or changed together with others in one transaction.

## Where it runs

- **SAPL Node:** the API is on by default at `/api/attributes`. It uses the authentication of the node, and the PDP id of a request is the PDP id of the authenticated client. Turn it off with `sapl server --no-attribute-api`.
- **A node that only administers attribute values:** `sapl server --no-pdp-api` turns off the SAPL HTTP API, the OpenID Authorization API and RSocket. The node still loads the configuration of its PDPs, bundles and extensions included, so it is administered like a node that decides.
- **Another Spring Boot application with an embedded PDP:** add this module as a dependency and set `io.sapl.attribute-api.enabled=true`. The API then brings its own authentication, see [Configuration](#configuration).

Both switches of the node are checked at runtime, so they also work in its native image.

## Where the values are stored

The API publishes every change to the attribute repository of the PDP id of the request and reads from it. Which repository that is, the configuration of the PDP decides:

- A PDP id with an `ext-attributerepository.json` uses the database it names: PostgreSQL, MongoDB or Redis. See the READMEs of `pdp-extensions/attribute-repository-core`, `attribute-repository-postgres`, `attribute-repository-mongo` and `attribute-repository-redis`.
- A PDP id without it keeps its values in the memory of the application. They are lost on restart, and only the PDPs of the same application read them. A node with the Attribute API but without the PDP API warns about this at start.

## Requests

The examples use the node on `localhost:8080` with an API key. Without authentication, leave out the `Authorization` header.

### Names, entities and arguments

- The attribute name is fully qualified: a library and a name, separated by one dot, for example `user.role`. Any other name is rejected with `400`.
- The entity is optional. `/api/attributes/user.role` addresses an environment attribute, `/api/attributes/alice/user.role` the attribute of the entity `alice`. The entity is text.
- Arguments are query parameters, `?arg=42&arg=eu`. An argument that is JSON is taken as JSON, any other as text.

### Put a value

Without a time to live the value stays until it is removed:

```bash
curl -X PUT -H "Authorization: Bearer sapl_a1b2c3_secret" -H "Content-Type: application/json" -d '{ "value": "admin" }' http://localhost:8080/api/attributes/alice/user.role
```

With a time to live of 60 seconds and two arguments. A time to live of zero or less does not limit the value:

```bash
curl -X PUT -H "Authorization: Bearer sapl_a1b2c3_secret" -H "Content-Type: application/json" -d '{ "value": { "level": 3 }, "ttl": 60 }' "http://localhost:8080/api/attributes/alice/user.clearance?arg=42&arg=eu"
```

### Remove a value

Removing where there is no value is no error:

```bash
curl -X DELETE -H "Authorization: Bearer sapl_a1b2c3_secret" http://localhost:8080/api/attributes/alice/user.role
```

### Change several values at once

A `PATCH` applies all changes of its body in one transaction: all of them take effect, or none. The operations are `put` and `delete`. Arguments are JSON values:

```bash
curl -X PATCH -H "Authorization: Bearer sapl_a1b2c3_secret" -H "Content-Type: application/json" -d '[ { "op": "put", "entity": "alice", "name": "user.role", "value": "admin" }, { "op": "put", "name": "site.mode", "arguments": [42], "value": "maintenance", "ttl": 600 }, { "op": "delete", "entity": "bob", "name": "user.role" } ]' http://localhost:8080/api/attributes
```

### Read values

One value:

```bash
curl -H "Authorization: Bearer sapl_a1b2c3_secret" http://localhost:8080/api/attributes/alice/user.role
"admin"
```

The values of the PDP id, each with its address. `limit` is at most `io.sapl.attribute-api.max-limit`, which is also the default. `offset` skips values:

```bash
curl -H "Authorization: Bearer sapl_a1b2c3_secret" "http://localhost:8080/api/attributes?limit=2&offset=0"
[{"entity":"alice","name":"user.clearance","arguments":[42,"eu"],"value":{"level":3}},{"entity":"alice","name":"user.role","arguments":[],"value":"admin"}]
```

The repository decides the order. It stays the same while the values do not change, so the pages of an unchanged repository list every value once.

The number of values of the PDP id:

```bash
curl -H "Authorization: Bearer sapl_a1b2c3_secret" "http://localhost:8080/api/attributes?count=true"
2
```

### Status codes

| Request | Status | Meaning |
|---------|--------|---------|
| `PUT`, `DELETE`, `PATCH` | `204` | The change took effect. A `DELETE` where there was no value also answers `204`. |
| `PUT`, `DELETE`, `PATCH` | `202` | The repository accepted the change, but its database could not be reached within 10 seconds. The change takes effect once the database is back. |
| `GET` | `200` | The value, the page or the count. |
| `GET` of one value | `404` | There is no value at the address. |
| any | `400` | The request is invalid: a name that is not fully qualified, more arguments than `max-arguments`, an invalid `limit` or `offset`, or an incomplete change in a batch. The body says which. |
| any | `401` | The authentication failed. |
| any | `404` | The Attribute API is turned off. |
| any | `503` | The repository cannot read, or it does not accept the change, for example because its queue is full or it is closed. Retry after the seconds in the `Retry-After` header. |
| any | `500` | An unexpected error. The body names no internals. |

## Command line

The `sapl attributes` commands of the node send the same requests:

```bash
sapl attributes publish --url http://localhost:8080 --token sapl_a1b2c3_secret --entity alice --name user.role --value admin --ttl 60
sapl attributes get --url http://localhost:8080 --token sapl_a1b2c3_secret --entity alice --name user.role
sapl attributes getall --url http://localhost:8080 --token sapl_a1b2c3_secret --limit 10 --offset 0
sapl attributes count --url http://localhost:8080 --token sapl_a1b2c3_secret
sapl attributes delete --url http://localhost:8080 --token sapl_a1b2c3_secret --entity alice --name user.role
```

`--arguments 42,eu` adds arguments. `--basic-auth user:password` authenticates with HTTP Basic instead of a token. A command exits with `0` on success and `1` otherwise.

`publish` sends a `--value` that is JSON as that JSON value, for example `42`, `true`, `null`, `'{"level":3}'` or `'[1,2]'`. Any other text is sent as a string, so `--value admin` and `--value '"admin"'` are the same. To send the text `42`, write `--value '"42"'`.

## Configuration

| Property | Default | Description |
|----------|---------|-------------|
| `io.sapl.attribute-api.enabled` | `true` in the node, `false` elsewhere | Turns the API on. |
| `io.sapl.attribute-api.default-pdp-id` | `default` | The PDP id of a request whose authentication names none. |
| `io.sapl.attribute-api.max-arguments` | `50` | The most arguments of one address. More are rejected with `400`. |
| `io.sapl.attribute-api.max-limit` | `1000` | The most values of one page, and the size of a page without `limit`. |
| `io.sapl.node.pdp-api.enabled` | `true` | Node only. Turns the SAPL HTTP API, the OpenID Authorization API and RSocket on or off. |

How many changes may wait for a database is set with `io.sapl.pdp.embedded.attribute-repository.capacity`.

### Authentication outside the node

In the node, the authentication of the node applies, see the README of `sapl-node`. In another application the API secures `/api/attributes` itself. At least one mode must be on, otherwise the application does not start:

| Property | Description |
|----------|-------------|
| `io.sapl.attribute-api.allow-no-auth` | Accepts requests without authentication. They all use the default PDP id. |
| `io.sapl.attribute-api.allow-basic-auth` | HTTP Basic with the users below. |
| `io.sapl.attribute-api.allow-api-key-auth` | Bearer API keys `sapl_<api-key-id>_<secret>` with the users below. |
| `io.sapl.attribute-api.allow-oauth2-auth` | OAuth2 JWTs from `spring.security.oauth2.resourceserver.jwt.issuer-uri`. The claim named by `io.sapl.attribute-api.oauth2.oidc-pdp-id-claim` (default `pdp_id`) holds the PDP id. |

Users are listed under `io.sapl.attribute-api.users`. Each has an `id` and a `pdp-id`, and for Basic a `username` and a `secret`, for API keys an `api-key-id` and an `api-key`. Secrets and keys are Argon2 hashes, which `sapl generate basic` and `sapl generate apikey` create:

```yaml
io.sapl.attribute-api:
  enabled: true
  allow-api-key-auth: true
  users:
    - id: "attribute-admin"
      pdp-id: "default"
      api-key-id: "a1b2c3"
      api-key: "$argon2id$v=19$m=16384,t=2,p=1$..."
```
