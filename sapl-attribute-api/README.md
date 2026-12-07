# SAPL Attribute API

The Attribute API changes and reads the attribute values of the attribute repository of an application with a PDP. Policies read these values like any other attribute. A value is written with an optional time to live, read or deleted, and the values are listed and counted with a filter. Several changes take effect together in one transaction.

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

Every request is a `POST` with a JSON body to `/api/attributes/<operation>`. The operations are `read`, `write`, `delete`, `list` and `count`. The body must be exactly one JSON object. A member the operation does not know is rejected with `400`, so a misspelt member never goes unnoticed. Numbers keep every digit, in the request and in the answer.

The examples use the node on `localhost:8080` with an API key. Without authentication, leave out the `Authorization` header.

### Addresses

An address names one attribute value with three members:

| Member | Required | Description |
|--------|----------|-------------|
| `name` | yes | The fully qualified attribute name: a library and a name, separated by one dot, for example `user.role`. |
| `entity` | no | Any JSON value, for example `"alice"` or `{"id": 7}`. Without it, the address is an environment attribute. |
| `arguments` | no | A JSON array of at most `io.sapl.attribute-api.max-arguments` values. Without it, the attribute has no arguments. |

The PDP id of an address is the PDP id of the request. Two addresses are the same if their values are equal as SAPL values, so `42` and `42.0` address the same argument.

### Write and delete values

`write` applies all operations of its body in one transaction: all of them take effect, or none. An operation writes a value, or deletes one with `"op": "delete"`. A `ttl` is a time to live as a whole number of seconds from 1 to 100 years. Without it, the value stays until it is deleted:

```bash
curl -X POST -H "Authorization: Bearer sapl_a1b2c3_secret" -H "Content-Type: application/json" -d '{"operations": [{"entity": "alice", "name": "user.role", "value": "admin"}, {"name": "site.mode", "arguments": [42], "value": "maintenance", "ttl": 600}, {"op": "delete", "entity": "bob", "name": "user.role"}]}' http://localhost:8080/api/attributes/write
```

`delete` removes the values at its addresses in one transaction. Deleting where there is no value is no error:

```bash
curl -X POST -H "Authorization: Bearer sapl_a1b2c3_secret" -H "Content-Type: application/json" -d '{"addresses": [{"entity": "alice", "name": "user.role"}, {"name": "site.mode", "arguments": [42]}]}' http://localhost:8080/api/attributes/delete
```

A transaction the database of the repository can never store, such as a MongoDB document beyond 16 MB, is rejected with `413` at once. A transaction the database refuses for its data, such as a value a constraint of the database forbids, is rejected with `422` at once and holds up no later change.

### Read a value

`read` takes an address and answers with the bare value:

```bash
curl -X POST -H "Authorization: Bearer sapl_a1b2c3_secret" -H "Content-Type: application/json" -d '{"entity": "alice", "name": "user.role"}' http://localhost:8080/api/attributes/read
"admin"
```

### List and count values

`list` answers with one page of values, each with its address. `count` answers with their number. Both take an optional `filter`. Without a filter or without a body, they take every value of the PDP id. `list` also takes `limit`, from 1 to `io.sapl.attribute-api.max-limit`, which is also the default, and `offset`, which defaults to 0:

```bash
curl -X POST -H "Authorization: Bearer sapl_a1b2c3_secret" -H "Content-Type: application/json" -d '{"filter": {"library": "user"}, "limit": 2, "offset": 0}' http://localhost:8080/api/attributes/list
[{"entity":"alice","name":"user.clearance","arguments":[42,"eu"],"value":{"level":3}},{"entity":"alice","name":"user.role","arguments":[],"value":"admin"}]
```

An entry of an environment attribute has no `entity`. The repository decides the order. It stays the same while the values do not change, so the pages of an unchanged repository list every value once.

```bash
curl -X POST -H "Authorization: Bearer sapl_a1b2c3_secret" -H "Content-Type: application/json" -d '{"filter": {"environment": true}}' http://localhost:8080/api/attributes/count
1
```

All conditions of a filter must hold:

| Member | Selects |
|--------|---------|
| `name` | The values of this fully qualified attribute name. Not together with `library`. |
| `library` | The values of the attributes of this library. Not together with `name`. |
| `entity` | The values of this entity, compared as SAPL values. Not together with `environment`. |
| `environment` | With `true`, the values of environment attributes only. `false` is the same as leaving it out. |
| `arguments` | An object from argument positions to values, for example `{"0": 42}`. The argument at each position must be equal to the value. |
| `argumentCount` | The values of addresses with exactly this number of arguments. |

### Status codes

| Request | Status | Meaning |
|---------|--------|---------|
| `write`, `delete` | `204` | The change took effect. A `delete` where there was no value also answers `204`. |
| `write`, `delete` | `413` | The change is too large for the database of the repository to ever store. Nothing took effect. |
| `write`, `delete` | `422` | The database of the repository refuses the change for its data. Nothing took effect, and sending it again does not help. |
| `read`, `list`, `count` | `200` | The value, the page or the number. |
| `read` | `404` | There is no value at the address. |
| any | `400` | The request is invalid: a body that is no JSON object, an unknown or missing member, a name that is not fully qualified, more arguments than `max-arguments`, a `ttl`, `limit` or `offset` out of its range, or conditions of a filter that contradict each other. The body says which. Nothing took effect. |
| any | `401` | The authentication failed. |
| any | `404` | The Attribute API is turned off. |
| any | `503` | The repository cannot read, or the change did not take effect, for example because its queue is full, it is closed, or its database could not be reached within 10 seconds. The change never takes effect later, unless it was on its way to the database when the connection broke. Sending it again is safe. Retry after the seconds in the `Retry-After` header. |
| any | `500` | An unexpected error. The body names no internals. |

## Command line

The `sapl attributes` commands of the node send the same requests. Every option that takes JSON must be exactly one JSON value, so a text is written in quotes: `--entity '"alice"'`. Anything else is a usage error, and nothing is sent.

```bash
sapl attributes write --url http://localhost:8080 --token sapl_a1b2c3_secret --entity '"alice"' --name user.role --value '"admin"' --ttl 60
sapl attributes read --url http://localhost:8080 --token sapl_a1b2c3_secret --entity '"alice"' --name user.role
sapl attributes list --url http://localhost:8080 --token sapl_a1b2c3_secret --filter '{"library":"user"}' --limit 10 --offset 0
sapl attributes count --url http://localhost:8080 --token sapl_a1b2c3_secret --filter '{"environment":true}'
sapl attributes delete --url http://localhost:8080 --token sapl_a1b2c3_secret --entity '"alice"' --name user.role
```

| Command | Options |
|---------|---------|
| `read`, `delete` | An address: `--name`, and optionally `--entity` and `--arguments`, the arguments as a JSON array such as `'[42, "eu"]'`. |
| `write` | An address with `--value` and an optional `--ttl` in seconds, or `-f <file>` with a body of `/api/attributes/write`. `-f -` reads it from stdin. |
| `list` | `--filter` as a JSON object, `--limit` and `--offset`. |
| `count` | `--filter` as a JSON object. |

`read`, `list` and `count` print the answer of the API, or write it to the file of `--output`. `--url` defaults to the environment variable `SAPL_URL`, else to `http://localhost:8080`. `--basic-auth user:password` authenticates with HTTP Basic instead of a token. Without either, the environment variables `SAPL_BASIC_AUTH` and `SAPL_BEARER_TOKEN` apply.

A command exits with `0` on success. If the API answers `202`, the change waits for the database of the repository, and the command prints a warning on stderr, which `sapl -q attributes ...` leaves out. A command exits with `1` if a file cannot be read, the node cannot be reached, or the API rejects the request or finds no value, and prints the reason. It exits with `2` if the command line is invalid, for example a JSON option that is no JSON, or `write` with both `-f` and `--value`. `sapl attributes <command> --help` shows the options of a command and examples.

## Configuration

| Property | Default | Description |
|----------|---------|-------------|
| `io.sapl.attribute-api.enabled` | `true` in the node, `false` elsewhere | Turns the API on. |
| `io.sapl.attribute-api.default-pdp-id` | `default` | The PDP id of a request whose authentication names none. |
| `io.sapl.attribute-api.max-arguments` | `50` | The most arguments of one address. More are rejected with `400`. |
| `io.sapl.attribute-api.max-limit` | `1000` | The most values of one page of `list`, and the size of a page without `limit`. |
| `io.sapl.node.pdp-api.enabled` | `true` | Node only. Turns the SAPL HTTP API, the OpenID Authorization API and RSocket on or off. |

How many changes may wait for a database is set with `io.sapl.pdp.embedded.attribute-repository.capacity`.

### Authentication outside the node

In the node, the authentication of the node applies, see the README of `sapl-node`. In another application the API secures `/api/attributes/*` itself. At least one mode must be on, otherwise the application does not start:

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
