# Mongo Attribute Repository Extension

## Overview

The Mongo attribute repository extension stores the attributes of a PDP in a MongoDB database. All SAPL Node or PDP instances that share the database see the same attributes. Every change is recorded as a transaction with a sequence number per PDP id, and every instance reports the transactions in this order. Instances learn of new transactions through a change stream and also look for them every second. It is intended to be used with the Attribute API Server, either embedded in the SAPL Node or as a standalone server.

## Setup

The repository creates its indexes when it connects. Every collection name starts with the collection prefix, `sapl_attributes` by default:

| Collection | Holds |
|------------|-------|
| `<prefix>_values` | The attribute values, one document per address and PDP id |
| `<prefix>_transactions` | The record of every transaction, kept for one hour |
| `<prefix>_sequence_numbers` | The last sequence number per PDP id |
| `<prefix>_receipts` | The sequence number of every committed transaction id, kept for seven days or the configured `receipt-retention` |

The database decides when a time to live ends, but by a recorded transaction, not by a TTL index. A running instance ends the values it watches when they are due. Values of addresses nobody watches end when the next instance looks at them. Never delete documents of the collections directly. A value deleted without a record stays with every instance that watches it.

Values in a collection of an earlier version of this extension are not taken over.

### Mandatory steps

The extension needs a replica set, for transactions and change streams. Add a replica set config to the `mongod.conf`:

**mongod.conf**:
```yaml
replication:
  replSetName: rs0
```

Restart MongoDB and initiate the replica set once within `mongosh` with `rs.initiate()`.

### Restoring a backup

The repository of every application remembers per PDP id the last transaction it has seen. Restoring a backup or rolling the database back to an earlier point lets the database count transactions again from an earlier number, and an application can then miss changes. Restart the PDPs after restoring a backup or rolling the database back.

### Many transactions at once

Before the repository of an application answers a subscription, it reports every transaction of the PDP id it has not seen yet. Until it is done, subscriptions and changes of all other PDP ids of this application wait. This is noticeable only if the application is behind by many transactions, for example right after another application imported many attributes at once.

## Configuration

1. Include the extension into the `pom.xml` of the PDP. The SAPL Node has it already included.
   ```xml
   <dependency>
     <groupId>io.sapl</groupId>
     <artifactId>attribute-repository-mongo</artifactId>
     <version>5.0.0-SNAPSHOT</version>
   </dependency>
   ```

2. Define an instance below `io.sapl.pdp.embedded.attribute-repositories.instances`, and name it in the field `attributeRepository` of the `pdp.json` of the PDP ids that use it, or in `default`. Invalid properties stop the start of the node. Examples can be found in the section [Examples](#examples).

    | Property | Required | Default | Description |
    |----------|----------|---------|-------------|
    | `type` | no | the name | Must be `mongo` for this extension. An instance named `mongo` needs none |
    | `host` | yes | | Host name of the MongoDB server |
    | `port` | yes | | Port of the MongoDB server |
    | `username` | no | | User for authentication |
    | `password` | no | | Password of the user. Only mandatory when `username` is set |
    | `database` | yes | | Database that stores the attributes |
    | `auth-database` | no | | Database that authenticates the user, only used with `username`. If not set, `database` is used as default |
    | `collection-name` | no | `sapl_attributes` | Prefix of the collections, must match `[A-Za-z_][A-Za-z0-9_]{0,40}` |
    | `receipt-retention` | no | `7d` | How long the database recognizes a repeated transaction, a duration with its unit such as `7d`, `12h` or `P7D`. Longer than zero and at most ten years |
    | `max-value-bytes` | no | `1048576` | The most bytes of one value, counted in UTF-8 as the database stores its text. A write of a larger value is rejected as too large, the Attribute API answers `413`. A whole number from `1` to `16773120`, the most a MongoDB document holds beside its other members |
    | `ssl-bundle` | no | | The Spring SSL bundle whose trust verifies the certificate of the server and whose options name the cipher suites and protocols of the connection. Without it the trust store of the JVM verifies it. The host name is always verified. A reload of the bundle is not followed |
    | `allow-insecure-transport` | no | `false` | Connects in clear text instead of TLS. The node warns at start. Excludes `ssl-bundle` |
    | `enabled`, `pdp-ids` | no | | As for every instance, see the SAPL Node configuration |

### Examples

#### Instance

A minimal configuration, which connects with TLS and trusts the certificate through the trust store of the JVM:

```yaml
io.sapl.pdp.embedded.attribute-repositories:
  default: mongo
  instances:
    mongo:
      host: mongo.example.com
      port: 27017
      database: sapl
```

A full and recommended configuration with a certificate authority in a PEM file:

```yaml
io.sapl.pdp.embedded.attribute-repositories:
  default: mongo
  instances:
    mongo:
      host: mongo.example.com
      port: 27017
      database: sapl
      username: sapl
      password: ${SAPL_MONGO_PASSWORD}
      auth-database: admin
      collection-name: sapl_attributes
      ssl-bundle: attribute-db

spring.ssl.bundle.pem.attribute-db:
  truststore:
    certificate: file:/etc/sapl/attribute-db-ca.pem
```

Secrets such as the password come from an environment variable or another property source through a placeholder and never belong in a file under version control.

#### Docker

The official MongoDB image can be used. The extension needs a replica set for change streams. Start `mongod` with a replica set and initiate it once:

```bash
docker run -d --name sapl-mongo -p 27017:27017 mongo:8 --replSet rs0 --bind_ip_all
docker exec sapl-mongo mongosh --quiet --eval 'rs.initiate({ _id: "rs0", members: [{ _id: 0, host: "localhost:27017" }] })'
```

The host in the members block must be reachable by the PDP because the MongoDB driver connects to the address the replica set announces.

The example is using no authentication. For production environments, please add authentication to MongoDB. See: [Deploy a Replica Set with Keyfile Authentication](https://www.mongodb.com/docs/manual/tutorial/deploy-replica-set-with-keyfile-access-control/).