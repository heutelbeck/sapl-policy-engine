# SAPL Attribute API

The Attribute API of SAPL Node changes and reads the attribute values of the attribute repository instances of the node. Policies read these values like any other attribute. A value is written with an optional time to live, read or deleted, and the values are listed and counted with a filter. Several changes take effect together in one transaction.

## Where it runs

- **SAPL Node:** the API is on by default at `/api/attributes/<instance>`. It uses the authentication of the node, and the PDP id of a request is the PDP id of the authenticated client. Turn it off with `sapl server --no-attribute-api`.
- **A node that only administers attribute values:** `sapl server --no-pdp-api` turns off the SAPL HTTP API, the OpenID Authorization API and RSocket. The node still loads the configuration of its PDPs, bundles and extensions included, so it is administered like a node that decides.

Both switches are read when the node starts, so they also work in its native image.

## Where the values are stored

The API publishes every change to the attribute repository instance the path of the request names and reads from it. The node defines its instances in `io.sapl.pdp.embedded.attribute-repositories`. A PDP id may use an instance unless the `pdp-ids` of the instance exclude it, and the node checks this for the API the same way as for the `pdp.json` of the PDP id. The policies of a PDP id read the instance the field `attributeRepository` of its `pdp.json` names, the instance named by `default` without it, so a value reaches them only if it is written to that instance:

- An instance on a database keeps the values there: PostgreSQL, MongoDB or Redis. See the READMEs of `pdp-extensions/attribute-repository-core`, `attribute-repository-postgres`, `attribute-repository-mongo` and `attribute-repository-redis`.
- The instance `volatile` keeps the values in the memory of the node. They are lost on restart, and only the PDPs of the same node read them. A node with the Attribute API but without the PDP API warns about this at start.
- Several nodes whose instances name the same database share its values. A change written through the API of one node reaches the policies of every node, also of a node without the API. When several nodes write at once, the database orders the transactions of a PDP id, every node sees them in this order, and the last one decides the value. The API has no conditional write.
- A PDP id whose `pdp.json` changes to another instance reads the values there. Nothing is copied, so the new instance holds only what was written to it. Its values in the instance before stay there and are back when it changes back.

## Requests

Every request is a `POST` with a JSON body to `/api/attributes/<instance>/<operation>`, for example `/api/attributes/volatile/read`. The instance is the name of an attribute repository instance of the node. The operations are `read`, `write`, `delete`, `list` and `count`. The body must be exactly one JSON object. A member the operation does not know is rejected with `400`, so a misspelt member never goes unnoticed. Numbers keep every digit, in the request and in the answer.

The examples use the node on `localhost:8080` with an API key. Without authentication, leave out the `Authorization` header.

### Addresses

An address names one attribute value with three members:

| Member | Required | Description |
|--------|----------|-------------|
| `name` | yes | The fully qualified attribute name: a library and a name, separated by one dot, for example `user.role`. |
| `entity` | no | Any JSON value, for example `"alice"` or `{"id": 7}`. Without it, the address is an environment attribute. |
| `arguments` | no | A JSON array of at most `io.sapl.node.attribute-api.max-arguments` values. Without it, the attribute has no arguments. |

An address holds within the PDP id of the request, so the same address under another PDP id names another value. Two addresses are the same if their values are equal as SAPL values, so `42` and `42.0` address the same argument.

### Write and delete values

`write` applies all operations of its body in one transaction: all of them take effect, or none. An operation writes a value, or deletes one with `"op": "delete"`. A `ttl` is a time to live as a whole number of seconds from 1 to 100 years. Without it, the value stays until it is deleted:

```bash
curl -X POST -H "Authorization: Bearer sapl_a1b2c3_secret" -H "Content-Type: application/json" -d '{"operations": [{"entity": "alice", "name": "user.role", "value": "admin"}, {"name": "site.mode", "arguments": [42], "value": "maintenance", "ttl": 600}, {"op": "delete", "entity": "bob", "name": "user.role"}]}' http://localhost:8080/api/attributes/volatile/write
```

`delete` removes the values at its addresses in one transaction. Deleting where there is no value is no error:

```bash
curl -X POST -H "Authorization: Bearer sapl_a1b2c3_secret" -H "Content-Type: application/json" -d '{"addresses": [{"entity": "alice", "name": "user.role"}, {"name": "site.mode", "arguments": [42]}]}' http://localhost:8080/api/attributes/volatile/delete
```

A transaction the database of the repository can never store, such as a MongoDB document beyond 16 MB, or with a value larger than `max-value-bytes` of the instance, by default 1 MiB, is rejected with `413` at once. Its detail names the limit in bytes. A transaction the database refuses for its data, such as a value a constraint of the database forbids, is rejected with `422` at once and holds up no later change.

### Read a value

`read` takes an address and answers with the bare value:

```bash
curl -X POST -H "Authorization: Bearer sapl_a1b2c3_secret" -H "Content-Type: application/json" -d '{"entity": "alice", "name": "user.role"}' http://localhost:8080/api/attributes/volatile/read
"admin"
```

### List and count values

`list` answers with one page of values, each with its address. `count` answers with their number. Both take an optional `filter`. Without a filter or without a body, they take every value of the PDP id. `list` also takes `limit`, from 1 to `io.sapl.node.attribute-api.max-limit`, which is also the default, and `offset`, which defaults to 0:

```bash
curl -X POST -H "Authorization: Bearer sapl_a1b2c3_secret" -H "Content-Type: application/json" -d '{"filter": {"library": "user"}, "limit": 2, "offset": 0}' http://localhost:8080/api/attributes/volatile/list
[{"entity":"alice","name":"user.clearance","arguments":[42,"eu"],"value":{"level":3}},{"entity":"alice","name":"user.role","arguments":[],"value":"admin"}]
```

An entry of an environment attribute has no `entity`. The repository decides the order. It stays the same while the values do not change, so the pages of an unchanged repository list every value once.

```bash
curl -X POST -H "Authorization: Bearer sapl_a1b2c3_secret" -H "Content-Type: application/json" -d '{"filter": {"environment": true}}' http://localhost:8080/api/attributes/volatile/count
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
| `write`, `delete` | `413` | The change is too large for the database of the repository to ever store, or holds a value larger than `max-value-bytes` of the instance. Nothing took effect. |
| any | `413` | The body is larger than `io.sapl.node.attribute-api.max-request-body-bytes`. The node stops reading it at the limit, and nothing reaches the repository. |
| `write`, `delete` | `422` | The database of the repository refuses the change for its data. Nothing took effect, and sending it again does not help. |
| `read`, `list`, `count` | `200` | The value, the page or the number. |
| `read` | `404` | There is no value at the address. The problem detail has the type `https://sapl.io/problems/no-attribute-value`. |
| any | `404` | The caller gets no attribute repository instance under the name of the path: the node has none of this name, or the PDP id of the caller may not use it. The answer is the same in both cases. The problem detail has the type `https://sapl.io/problems/no-attribute-repository`. |
| any | `400` | The request is invalid: a body that is no JSON object, an unknown or missing member, a name that is not fully qualified, more arguments than `max-arguments`, a `ttl`, `limit` or `offset` out of its range, or conditions of a filter that contradict each other. The `detail` says which. Nothing took effect. |
| any | `401` | The authentication failed. The `WWW-Authenticate` header names every kind of credentials the node accepts, HTTP Basic first, then `Bearer` for OAuth2 and API keys. With OAuth2 the `Bearer` challenge is the one of OAuth2. A request with the header `X-Requested-With: XMLHttpRequest` is not asked for HTTP Basic, so a browser shows no login dialog, and gets the same problem detail. |
| any | `404` | The Attribute API is turned off, or the operation is unknown. The answer has not the type `https://sapl.io/problems/no-attribute-value`, so a client tells it apart from an address without a value. |
| any | `405` | The method is not `POST`. The `Allow` header names `POST`. |
| any | `503` | The repository cannot read, or the change did not take effect, for example because its queue is full, it is closed, or its database could not be reached within 10 seconds. The change never takes effect later, unless it was on its way to the database when the connection broke. Sending it again is safe. Retry after the seconds in the `Retry-After` header. |
| any | `500` | An unexpected error. The `detail` names no internals. |

The Attribute API answers every refused request with a problem detail of [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) as `application/problem+json`. It has the `title` of the status, the `status` and a `detail` that says why:

```json
{"title": "Bad Request", "status": 400, "detail": "The member 'surplus' is unknown here."}
```

Only the problem detail of an address without a value has a `type`, `https://sapl.io/problems/no-attribute-value`. Every other problem detail has none, which stands for `about:blank`, so its status says what went wrong. This holds also for the errors the server answers before the Attribute API: a request without credentials or with wrong credentials (`401`), a request to a turned-off API or an unknown operation (`404`) and another method than `POST` (`405`). Their `detail` is a fixed sentence of the node and never names internals.

## Command line

The `sapl attributes` commands of the node send the same requests. Every command names the attribute repository instance with `--attribute-repository`, which has no default. Every option that takes JSON must be exactly one JSON value, so a text is written in quotes: `--entity '"alice"'`. Anything else is a usage error, and nothing is sent.

```bash
sapl attributes write --url https://localhost:8443 --attribute-repository volatile --token sapl_a1b2c3_secret --entity '"alice"' --name user.role --value '"admin"' --ttl 60
sapl attributes read --url https://localhost:8443 --attribute-repository volatile --token sapl_a1b2c3_secret --entity '"alice"' --name user.role
sapl attributes list --url https://localhost:8443 --attribute-repository volatile --token sapl_a1b2c3_secret --filter '{"library":"user"}' --limit 10 --offset 0
sapl attributes count --url https://localhost:8443 --attribute-repository volatile --token sapl_a1b2c3_secret --filter '{"environment":true}'
sapl attributes delete --url https://localhost:8443 --attribute-repository volatile --token sapl_a1b2c3_secret --entity '"alice"' --name user.role
```

| Command | Options |
|---------|---------|
| `read`, `delete` | An address: `--name`, and optionally `--entity` and `--arguments`, the arguments as a JSON array such as `'[42, "eu"]'`. |
| `write` | An address with `--value` and an optional `--ttl` in seconds, or `-f <file>` with a body of `/api/attributes/<instance>/write`. `-f -` reads it from stdin. |
| `list` | `--filter` as a JSON object, `--limit` and `--offset`. |
| `count` | `--filter` as a JSON object. |

`read`, `list` and `count` print the answer of the API, or write it to the file of `--output`. `--url` defaults to the environment variable `SAPL_URL`, else to `https://localhost:8443`. A URL without TLS is refused, since attribute values and credentials can be read and changed on the network. A node without TLS, such as the node on `localhost:8080` out of the box, needs `--insecure` and its `http://` URL given with `--url`. `--insecure` also skips the verification of the TLS certificate. Use it only during development. `--basic-auth user:password` authenticates with HTTP Basic instead of a token. Without either, the environment variables `SAPL_BASIC_AUTH` and `SAPL_BEARER_TOKEN` apply.

A command exits with `0` on success. A command exits with `1` if a file cannot be read, the node cannot be reached, or the API rejects the request or finds no value, and prints the reason: the `detail` of the problem detail, else the reason phrase of the status. A `404` with the type of a caller without the attribute repository instance is told with the name of the instance. A `404` without one of the two types is told as a node that offers no Attribute API at the URL. It exits with `2` if the command line is invalid, for example a JSON option that is no JSON, or `write` with both `-f` and `--value`. `sapl attributes <command> --help` shows the options of a command and examples.

## Configuration

| Property | Default | Description |
|----------|---------|-------------|
| `io.sapl.node.attribute-api.enabled` | `true` | Turns the API on or off. |
| `io.sapl.node.attribute-api.max-arguments` | `50` | The most arguments of one address. More are rejected with `400`. |
| `io.sapl.node.attribute-api.max-limit` | `1000` | The most values of one page of `list`, and the size of a page without `limit`. |
| `io.sapl.node.attribute-api.max-request-body-bytes` | `1048576` | The largest request body in bytes. A larger one is refused with `413`. The default of 1 MiB fits ordinary attribute values and batches of them. An operator who writes larger values raises it. |
| `io.sapl.node.default-pdp-id` | `default` | The PDP id of a request whose authentication names none. |
| `io.sapl.node.pdp-api.enabled` | `true` | Turns the SAPL HTTP API, the OpenID Authorization API and RSocket on or off. |

How many changes may wait for a database is set with `io.sapl.pdp.embedded.attribute-repository.capacity`.

The authentication of the node applies to the API, see the [README](README.md) of the node.
