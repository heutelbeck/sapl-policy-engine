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
| `<prefix>_receipts` | The sequence number of every committed transaction id, kept for seven days or the configured `receiptRetention` |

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

2. Place an `ext-attributerepository.json` in the folder of the PDP. Examples can be found in the section [Examples](#examples).

    | Field | Required | Default | Description |
    |-------|----------|---------|-------------|
    | `type` | yes | | Must be `mongo` for this extension |
    | `host` | yes | | Hostname of the MongoDB server |
    | `port` | yes | | Port of the MongoDB server |
    | `username` | no | | User for authentication. |
    | `password` | no | | Password of the user. Only mandatory when user is set. |
    | `database` | yes | | Database that stores the attributes |
    | `authDatabase` | no | | Database that authenticates the user, Only used with `username`. If not set, `database` is used as default. |
    | `collectionName` | no | `sapl_attributes` | Prefix of the collections, must match `[A-Za-z_][A-Za-z0-9_]{0,40}` |
    | `receiptRetention` | no | `P7D` | How long the database recognizes a repeated transaction, as an ISO-8601 duration such as `P7D` or `PT12H`. Longer than zero and at most ten years |
    | `maxValueBytes` | no | `1048576` | The most bytes of one value, counted in UTF-8 as the database stores its text. A write of a larger value is rejected as too large, the Attribute API answers `413`. A whole number from `1` to `16773120`, the most a MongoDB document holds beside its other members |

### Examples

#### Extension

A minimal configuration:

**`ext-attributerepository.json`**
```json
{
    "type": "mongo",
    "host": "localhost",
    "port": 27017,
    "database": "sapl"
}
```

A full and recommended configuration. The credentials are stored in the secrets file below.

**`ext-attributerepository.json`**
```json
{
    "type": "mongo",
    "host": "localhost",
    "port": 27017,
    "database": "sapl",
    "authDatabase": "admin",
    "collectionName": "sapl_attributes"
}
```

Secrets should be sealed. You can find more here: [PDP Configuration](https://github.com/heutelbeck/sapl-policy-engine/blob/master/sapl-documentation/2_2_PDPConfiguration.md).

A cleartext secrets file is only for development use. You need to set `io.sapl.pdp.embedded.secrets.accept-unencrypted` to `true`. Also see: [Spring integration](https://github.com/heutelbeck/sapl-policy-engine/blob/master/sapl-documentation/6_3_Spring.md). A cleartext example is given here:

**`ext-attributerepository-secrets.json`**
```json
{
    "username": "sapl",
    "password": "mySecret"
}
```

#### Docker

The official MongoDB image can be used. The extension needs a replica set for change streams. Start `mongod` with a replica set and initiate it once:

```bash
docker run -d --name sapl-mongo -p 27017:27017 mongo:8 --replSet rs0 --bind_ip_all
docker exec sapl-mongo mongosh --quiet --eval 'rs.initiate({ _id: "rs0", members: [{ _id: 0, host: "localhost:27017" }] })'
```

The host in the members block must be reachable by the PDP because the MongoDB driver connects to the address the replica set announces.

The example is using no authentication. For production environments, please add authentication to MongoDB. See: [Deploy a Replica Set with Keyfile Authentication](https://www.mongodb.com/docs/manual/tutorial/deploy-replica-set-with-keyfile-access-control/).