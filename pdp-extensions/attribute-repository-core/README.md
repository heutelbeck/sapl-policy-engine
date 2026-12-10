# Attribute Repository Core Extension

## Overview

This module is the base of the attribute repository instances of a PDP, in SAPL Node and in an application with the SAPL Spring Boot starter. The module cannot be used on its own. The modules `attribute-repository-postgres`, `attribute-repository-mongo` and `attribute-repository-redis` bring it automatically as dependency.

## How the module works

- `AttributeRepositoryFactory` builds the attribute repository instances once from the properties below a prefix. SAPL Node and the SAPL Spring Boot starter read `io.sapl.pdp.embedded.attribute-repositories`. The instance `volatile` keeps its values in memory and always exists. Every other instance keeps them in the database of its `type`, also several instances of one type. Each instance is shared among the PDP ids that use it, and all are closed at shutdown. The documentation of the SAPL Node configuration lists the properties with an example.
- Invalid settings stop the start with a message that names the instance and the property, never a value: an unknown property, a value of the wrong type, a required property that is blank, a placeholder that cannot be resolved, a duration without a unit, an invalid name, an unknown type or one whose module is missing, `pdp-ids.allow` with `pdp-ids.deny`, an entry of them that cannot be a PDP id, a `max-value-bytes` out of range, a `default` that names no enabled instance, an unknown `ssl-bundle` and a setting below the prefix written with a dot for its hyphen, as an environment variable with an underscore for the hyphen gives it. A database that cannot be reached does not stop the start. The attributes of its instance are unavailable until it is back.
- An instance on a database connects with TLS and verifies the certificate and the host name, with the trust of the Spring SSL bundle named in `ssl-bundle` or else of the JVM. It enables only the cipher suites and protocols that the options of the bundle name. The bundle is read once at start, and a reload of the bundle is not followed. Only `allow-insecure-transport: true` connects in clear text, with a warning at start that names the instance.
- Whether a PDP id may use an instance depends on the `pdp-ids` of the instance alone. The same check decides for the `pdp.json` of the PDP id and for a request of the Attribute API of SAPL Node, which names its instance in the path.
- `max-value-bytes` limits the size of one value, counted in bytes of its text for the database in UTF-8, by default to 1 MiB (`1048576`). A write of a larger value is rejected as too large before it reaches the database, and the Attribute API answers `413`. The address of the value does not count. The limit is a whole number from `1` to what the database holds, see the READMEs of the other modules, and for `volatile` up to `268435456`.
- The field `attributeRepository` of `pdp.json` names the instance of a PDP id, the instance named by `default` without it. A configuration that names an unknown or disabled instance, or one whose `pdp-ids` do not allow the PDP id, is rejected, and the PDP id keeps its last configuration. A new configuration only changes the instance the PDP id uses. Nothing is built or closed, and no value is taken along to the new instance.
- The database modules are found via the Java `ServiceLoader`. No further configuration is needed.
- An embedded PDP of the SAPL Spring Boot starter builds its instances from the same properties. Without them it has the instance `volatile`. An instance on a database needs the module of its database as a dependency of the application. An application that provides an `AttributeRepositoryRegistry` bean replaces these instances. A PDP built with `PolicyDecisionPointBuilder` has the one instance `volatile`, takes other instances through `withAttributeRepositoryRegistry` and has none with `withNoRepositories`. A `pdp.json` that names an instance the PDP does not have is rejected.

## Adding a database extension

A new database can be supported by implementing the `AttributeRepositoryProvider` interface. The following methods need to be implemented:

| Method | To-Do |
|--------|-------|
| `type()` | Name used in the property `type` of an instance |
| `mostValueBytes()` | The most bytes the text of one value can have in the database, the largest `max-value-bytes` the extension accepts |
| `createStore(settings, transport)` | Creates the access to the database from the properties of the instance and connects with TLS through the SSL bundle of `transport`, or in clear text when it has none. `transport.sslContext()` is an SSL context of the bundle that applies its options. `ProviderFields.bind` binds the properties to a record, which a `RuntimeHintsRegistrar` named in `META-INF/spring/aot.factories` registers for a native image. A missing or invalid property is an `InvalidSettingsException` |

The provider has to be registered in the file `src/main/resources/META-INF/services/io.sapl.extensions.attributerepository.AttributeRepositoryProvider` with its fully qualified class name.
