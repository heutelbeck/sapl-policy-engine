# Redis Attribute Repository Extension

## Overview

The Redis attribute repository extension stores the attributes of a PDP in a Redis database. All SAPL Node or PDP instances that share the database see the same attributes. Every change is recorded as a transaction with a sequence number per PDP id, and every instance reports the transactions in this order. Each change runs as one Lua script, which Redis performs without anything in between. Instances learn of new transactions through Redis Pub/Sub and also look for them every second. It is intended to be used with the Attribute API Server, either embedded in the SAPL Node or as a standalone server.

## Setup

Redis 7 or later is needed. No setup of Redis is required. A user restricted by ACL needs the commands `GET`, `SET`, `INCR`, `HSET`, `HDEL`, `HGET`, `ZADD`, `ZREM`, `ZSCORE`, `ZRANGEBYSCORE`, `ZRANGEBYLEX`, `ZLEXCOUNT`, `XADD`, `XRANGE`, `TIME`, `EVALSHA`, `EVAL`, `SCRIPT` and `SUBSCRIBE` on these keys and channels. Without one of the writing commands a commit fails before it changes anything. `PUBLISH` and `XTRIM` are optional: without them other nodes notice changes only by polling, and old records stay. Every key of a PDP id starts with the hash tag `{<prefix>:<pdpId>}`, so that all of them lie in one slot of a cluster. The prefix is `sapl_attributes` by default:

| Key | Holds |
|-----|-------|
| `{<prefix>:<pdpId>}:values` | A hash of the attribute values by address |
| `{<prefix>:<pdpId>}:addresses` | A sorted set of the addresses that hold a value, each as its attribute name, a zero byte and the address, so that the values of a name or a library are listed without reading the others |
| `{<prefix>:<pdpId>}:expires` | A sorted set of the addresses whose time to live is limited, by its end |
| `{<prefix>:<pdpId>}:sequence` | The last sequence number. The scripts handle it as a Lua number, which is exact up to 2^53. At a million transactions per second a PDP id reaches it after about 285 years |
| `{<prefix>:<pdpId>}:transactions` | A stream with the record of every transaction, kept for at least one hour |
| `{<prefix>:<pdpId>}:receipt:<transactionId>` | The sequence number of a committed transaction id, kept for seven days or the configured `receipt-retention` |

The database decides when a time to live ends, but by a recorded transaction, not by an expiry of Redis. A running instance ends the values it watches when they are due. Values of addresses nobody watches end when the next instance looks at them. Never change these keys directly. A value changed without a record stays with every instance that watches it.

Old records are deleted when a PDP id records its next transaction. The stream of a PDP id that stays quiet keeps its last records until then.

Values under keys of an earlier version of this extension are not taken over.

### Recommended steps

1. Let Redis never evict keys of the repository, with `maxmemory-policy noeviction`, or give the repository a Redis of its own. An evicted receipt lets a repeated transaction take effect twice, and an evicted sequence number breaks the order of a PDP id. Do not share the Redis with a cache that relies on eviction.

2. Enable persistence in the `redis.conf`. Otherwise all attributes are lost when Redis restarts:

   ```
   appendonly yes
   appendfsync everysec
   ```

### Redis Cluster

With `cluster: true` the repository works on a Redis Cluster. Every key of a PDP id carries the hash tag `{<prefix>:<pdpId>}`, so all of them lie in one slot and every script of a PDP id runs on the master that holds it. The PDP ids spread over the masters. A change is announced by `PUBLISH`, which the cluster delivers to the subscribers on every node. The repository follows the cluster when its slots move. Let the nodes of the cluster bus talk over TLS (`tls-cluster yes`) or over a network only trusted hosts can reach.

### Restoring a backup

The repository of every application remembers per PDP id the last transaction it has seen. Restoring a backup or rolling the database back to an earlier point lets the database count transactions again from an earlier number, and an application can then miss changes. Restart the PDPs after restoring a backup or rolling the database back.

### Many transactions at once

Before the repository of an application answers a subscription, it reports every transaction of the PDP id it has not seen yet. Until it is done, subscriptions and changes of all other PDP ids of this application wait. This is noticeable only if the application is behind by many transactions, for example right after another application imported many attributes at once.

## Configuration

1. Include the extension into the `pom.xml` of the PDP. The SAPL Node has it already included.
   ```xml
   <dependency>
     <groupId>io.sapl</groupId>
     <artifactId>attribute-repository-redis</artifactId>
     <version>5.0.0-SNAPSHOT</version>
   </dependency>
   ```

2. Define an instance below `io.sapl.pdp.embedded.attribute-repositories.instances`, and name it in the field `attributeRepository` of the `pdp.json` of the PDP ids that use it, or in `default`. Invalid properties stop the start of the node. Examples can be found in the section [Examples](#examples).

    | Property | Required | Default | Description |
    |----------|----------|---------|-------------|
    | `type` | no | the name | Must be `redis` for this extension. An instance named `redis` needs none |
    | `host` | yes | | Host name of the Redis server |
    | `port` | yes | | Port of the Redis server |
    | `password` | no | | Password, ignored if blank |
    | `database` | no | `0` | Redis database index. A Redis Cluster has only the database `0` |
    | `cluster` | no | `false` | `true` for a Redis Cluster. Then `host` and `port` name one of its nodes, from which the repository learns the others. It connects to them as to this node |
    | `key-prefix` | no | `sapl_attributes` | Prefix of the keys, must match `[A-Za-z_][A-Za-z0-9_]{0,40}` |
    | `receipt-retention` | no | `7d` | How long the database recognizes a repeated transaction, a duration with its unit such as `7d`, `12h` or `P7D`. Longer than zero and at most ten years |
    | `max-value-bytes` | no | `1048576` | The most bytes of one value, counted in UTF-8 as the database stores its text. A write of a larger value is rejected as too large, the Attribute API answers `413`. A whole number from `1` to `268435456`, the most the operations of one transaction take in Redis |
    | `ssl-bundle` | no | | The Spring SSL bundle whose trust verifies the certificate of the server and whose options name the cipher suites and protocols of the connection. Without it the trust store of the JVM verifies it. The host name is always verified. A reload of the bundle is not followed |
    | `allow-insecure-transport` | no | `false` | Connects in clear text instead of TLS. The node warns at start. Excludes `ssl-bundle` |
    | `enabled`, `pdp-ids` | no | | As for every instance, see the SAPL Node configuration |

### Examples

#### Instance

A minimal configuration, which connects with TLS and trusts the certificate through the trust store of the JVM:

```yaml
io.sapl.pdp.embedded.attribute-repositories:
  default: redis
  instances:
    redis:
      host: redis.example.com
      port: 6379
```

A full and recommended configuration with a certificate authority in a PEM file:

```yaml
io.sapl.pdp.embedded.attribute-repositories:
  default: redis
  instances:
    redis:
      host: redis.example.com
      port: 6379
      database: 1
      password: ${SAPL_REDIS_PASSWORD}
      ssl-bundle: attribute-db

spring.ssl.bundle.pem.attribute-db:
  truststore:
    certificate: file:/etc/sapl/attribute-db-ca.pem
```

Secrets such as the password come from an environment variable or another property source through a placeholder and never belong in a file under version control.

#### Docker

The official Redis image can be used:

```bash
docker run -d --name sapl-redis -p 6379:6379 redis:8 redis-server --appendonly yes --appendfsync everysec
```

The example uses no password. For production environments add authentication, see [Redis security](https://redis.io/docs/latest/operate/oss_and_stack/management/security/).