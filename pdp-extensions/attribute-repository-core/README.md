# Attribute Repository Core Extension

## Overview

This module is the base of the attribute repository extensions. It lets the PDP use one attribute repository per PDP ID. The module cannot be used on its own. The modules `attribute-repository-postgres`, `attribute-repository-mongo`, `attribute-repository-redis` bring it automatically as dependency.

## How the module works

The module is adding the following functionality to the PDP:

- Each PDP folder can contain an `ext-attributerepository.json` file. Its field `type` determines which database extension is used. The credentials of the database belong in `ext-attributerepository-secrets.json` or its sealed form `ext-attributerepository-secrets.sealed.json`. Both files are merged into the settings of the database, the secrets last. The READMEs of the other modules list the settings. A PDP without these files uses an `InMemoryAttributeRepository` shared by all such PDPs.
- The type `memory` names no database. A PDP of this type uses the shared `InMemoryAttributeRepository` as without the files, and the file sets only `maxValueBytes` for this PDP. It needs no secrets, and settings it does not know are ignored, as by the database extensions. A PDP that changes between no files and `memory` keeps its values. A PDP that changes from memory to a database reads the values of the database, and its values in memory are back when it changes to memory again.
- The setting `maxValueBytes` limits the size of one value, counted in bytes of its text for the database in UTF-8, by default to 1 MiB (`1048576`). A write of a larger value is rejected as too large before it reaches the database, and the Attribute API answers `413`. The address of the value does not count. The setting is a whole number from `1` to what the database holds, see the READMEs of the other modules, and for `memory` up to `2147483647`. A PDP without these files keeps the default.
- A configuration whose `type` is neither `memory` nor names a database extension on the class path, or whose `maxValueBytes` is invalid, is rejected, and the PDP keeps its last configuration. A repository whose other settings are invalid makes the attributes of its PDP unavailable until a new configuration replaces it.
- A new configuration with unchanged settings keeps its repository. Changed settings replace it: the attributes the PDP subscribed are read from the new database, and the old repository is closed. A database that cannot be reached makes its attributes unavailable until it is back.
- The embedded PDP of `sapl-spring-pdp` picks the module up by itself. An application that provides an `AttributeRepository` or an `ExtensionsProcessor` bean of its own keeps it, and then no repository is built from the extension.
- The database extensions are found via the Java `ServiceLoader`. No further configuration is needed.

## Adding a database extension

A new database can be supported by implementing the `AttributeRepositoryProvider` interface. The following methods need to be implemented:

| Method | To-Do |
|--------|-------|
| `type()` | Name used in the field `type` of the `ext-attributerepository.json` |
| `mostValueBytes()` | The most bytes the text of one value can have in the database, the largest `maxValueBytes` the extension accepts |
| `createStore(settings)` | Creates the access to the database from the merged settings. It throws an `IllegalArgumentException` for an invalid setting. `ProviderFields` reads the usual kinds of settings |

The provider has to be registered in the file `src/main/resources/META-INF/services/io.sapl.extensions.attributerepository.AttributeRepositoryProvider` with its fully qualified class name.