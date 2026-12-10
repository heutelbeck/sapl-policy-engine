# PostgreSQL Attribute Repository Extension

## Overview

The Postgres attribute repository extension stores the attributes of a PDP in a PostgreSQL database. All SAPL Node or PDP instances that share the database see the same attributes. Every change is recorded as a transaction with a sequence number per PDP id, and every instance reports the transactions in this order. Instances learn of new transactions through `LISTEN` and `NOTIFY` and also look for them every second. It is intended to be used with the Attribute API Server, either embedded in the SAPL Node or as a standalone server.

## Setup

The repository creates its tables and functions when it first connects. A connection that finds them in the current version changes nothing and takes no lock. Every name starts with the table prefix, `sapl_attributes` by default:

| Name | Holds |
|------|-------|
| `<prefix>_values` | The attribute values, one row per address and PDP id |
| `<prefix>_transactions` | The record of every transaction, kept for one hour |
| `<prefix>_sequence_numbers` | The last sequence number per PDP id |
| `<prefix>_receipts` | The sequence number of every committed transaction id, kept for seven days or the configured `receipt-retention` |

The database decides when a time to live ends. A running instance ends the values it watches when they are due. Values of addresses nobody watches end when the next instance looks at them. The extension `pg_cron` is recommended to end them and to delete old records at an interval, also while no instance runs.

Values in a table of an earlier version of this extension are not taken over.

### Mandatory steps

1. Create a database, e.g. `CREATE DATABASE sapl_attributes;`

2. The role needs the privilege to create tables and functions in the schema: `GRANT CREATE, USAGE ON SCHEMA public TO <role>;`. Since PostgreSQL 15 this privilege is no longer granted by default.

### Recommended steps

1. Add the line `cron.database_name = 'sapl_attributes'` to the file `postgresql.conf`. This sets the default name for the cronjob database.

2. Add the extension `shared_preload_libraries = 'pg_cron'` to the file `postgresql.conf`. A restart of Postgres is required to activate the extension. Also add `cron.use_background_workers = on` to `postgresql.conf` if local connections require a password. Otherwise `pg_cron` runs each job over a new connection without a password and the job fails.

3. Connect as a superuser to the database `sapl_attributes` and activate the extension: `CREATE EXTENSION pg_cron;`

4. Grant the role privileges to use the schema `GRANT USAGE ON SCHEMA cron TO <role>;`.

5. Once an instance has created the functions, schedule the jobs as the role:

```sql
SELECT cron.schedule('sapl-attributes-end-due', '* * * * *', $$SELECT sapl_attributes_end_due_everywhere()$$);
SELECT cron.schedule('sapl-attributes-trim', '*/10 * * * *', $$SELECT sapl_attributes_trim(interval '1 hour', interval '7 days')$$);
```

Never delete rows of the tables directly. A value deleted without a record stays with every instance that watches it.

### Writers outside SAPL

Other applications change attribute values through the function `<prefix>_commit(pdp_id, transaction_id, operations)`. It takes a JSON array of operations, each `{"address": "...", "value": "...", "timeToLive": ...}`. The address and the value are JSON strings that hold their text as `AttributeEncoding` writes it, the value `null` removes the attribute and the time to live is given in microseconds, longer than zero and at most 100 years, or `null`. A transaction id that was committed before is not committed again, so a writer may repeat a call whose answer it lost, as long as the receipt is kept, seven days by default. The transaction id may be `NULL`. Then nothing protects the call against being repeated.

### Restoring a backup

The repository of every application remembers per PDP id the last transaction it has seen. Restoring a backup or rolling the database back to an earlier point lets the database count transactions again from an earlier number, and an application can then miss changes. Restart the PDPs after restoring a backup or rolling the database back.

### Many transactions at once

Before the repository of an application answers a subscription, it reports every transaction of the PDP id it has not seen yet. Until it is done, subscriptions and changes of all other PDP ids of this application wait. This is noticeable only if the application is behind by many transactions, for example right after another application imported many attributes at once.

## Configuration

1. Include the extension into the `pom.xml` of the PDP. The SAPL Node has it already included.
   ```xml
   <dependency>
     <groupId>io.sapl</groupId>
     <artifactId>attribute-repository-postgres</artifactId>
     <version>5.0.0-SNAPSHOT</version>
   </dependency>
   ```

2. Define an instance below `io.sapl.pdp.embedded.attribute-repositories.instances`, and name it in the field `attributeRepository` of the `pdp.json` of the PDP ids that use it, or in `default`. Invalid properties stop the start of the node. Examples can be found in the section [Examples](#examples).

    | Property | Required | Default | Description |
    |----------|----------|---------|-------------|
    | `type` | no | the name | Must be `postgres` for this extension. An instance named `postgres` needs none |
    | `host` | yes | | Host name of the PostgreSQL server |
    | `port` | yes | | Port of the PostgreSQL server |
    | `username` | yes | | User/Role used by the application |
    | `password` | yes | | Password of the user/role used by the application |
    | `database` | yes | | Database that stores the attributes |
    | `table-name` | no | `sapl_attributes` | Prefix of the tables and functions. It must match the regex pattern `[a-z_][a-z0-9_]*` and have at most 40 characters |
    | `receipt-retention` | no | `7d` | How long the database recognizes a repeated transaction, a duration with its unit such as `7d`, `12h` or `P7D`. Longer than zero and at most ten years |
    | `max-value-bytes` | no | `1048576` | The most bytes of one value, counted in UTF-8 as the database stores its text. A write of a larger value is rejected as too large, the Attribute API answers `413`. A whole number from `1` to `134217728`, the most the operations of one transaction take in PostgreSQL |
    | `ssl-bundle` | no | | The Spring SSL bundle whose trust verifies the certificate of the server and whose options name the cipher suites and protocols of the connection. Without it the trust store of the JVM verifies it. The host name is always verified. A reload of the bundle is not followed |
    | `allow-insecure-transport` | no | `false` | Connects in clear text instead of TLS. The node warns at start. Excludes `ssl-bundle` |
    | `enabled`, `pdp-ids` | no | | As for every instance, see the SAPL Node configuration |

### Examples

#### Instance

A configuration with TLS whose certificate authority is in a PEM file, as a property file of the node:

```yaml
io.sapl.pdp.embedded.attribute-repositories:
  default: postgres
  instances:
    postgres:
      host: db.example.com
      port: 5432
      database: sapl_attributes
      username: sapl
      password: ${SAPL_DB_PASSWORD}
      ssl-bundle: attribute-db

spring.ssl.bundle.pem.attribute-db:
  truststore:
    certificate: file:/etc/sapl/attribute-db-ca.pem
```

Two instances on two databases for two groups of PDP ids, a local one in clear text for development:

```yaml
io.sapl.pdp.embedded.attribute-repositories:
  instances:
    kundea:
      type: postgres
      host: db-a.example.com
      port: 5432
      database: sapl_attributes
      username: sapl
      password: ${KUNDEA_DB_PASSWORD}
      pdp-ids:
        allow: [kundea]
    local:
      type: postgres
      host: localhost
      port: 5432
      database: sapl_attributes
      username: sapl
      password: ${LOCAL_DB_PASSWORD}
      table-name: sapl_dev_attributes
      allow-insecure-transport: true
```

Secrets such as the password come from an environment variable or another property source through a placeholder and never belong in a file under version control.

#### Docker

The official PostgreSQL image doesn't contain the library `pg_cron`. You can build an image with the following Dockerfile:

```dockerfile
FROM postgres:18
RUN apt-get update && apt-get install -y --no-install-recommends postgresql-18-cron \
    && rm -rf /var/lib/apt/lists/*
ENV POSTGRES_DB=sapl_attributes POSTGRES_USER=sapl
COPY init.sql /docker-entrypoint-initdb.d/init.sql
CMD ["postgres", "-c", "shared_preload_libraries=pg_cron", "-c", "cron.database_name=sapl_attributes"]
```

Also create the `init.sql` that's executed once at the first startup:

```sql
CREATE EXTENSION pg_cron;
GRANT USAGE ON SCHEMA cron TO sapl;
```

Now build the image and start the container:

```bash
docker build -t sapl-postgres .
docker run -d --name sapl-postgres -p 5432:5432 -e POSTGRES_PASSWORD=<password> sapl-postgres
```