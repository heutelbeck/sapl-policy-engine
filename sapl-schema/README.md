<!--

    Copyright (C) 2017-2026 Dominic Heutelbeck (dominic@heutelbeck.com)

    SPDX-License-Identifier: Apache-2.0

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

        http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
-->

# SAPL profile of JSON Schema 2020-12

The profile is published as a meta-schema at
[https://sapl.io/schemas/5.0.0/sapl-schema-profile.schema.json](https://sapl.io/schemas/5.0.0/sapl-schema-profile.schema.json).

A schema describes the JSON values allowed at a place in a policy. Compilation checks the
whole schema, including unused definitions and referenced variable schemas. An unknown
keyword, a malformed keyword value or a feature outside this profile fails compilation.
No resource is fetched. SAPL undefined and error values anywhere in a schema or in a value
are invalid, even in examples, defaults, extra fields or unchecked array elements.

## Use in SAPL

The functions of the `jsonschema` library check values against schemas of this profile
with the default limits. `jsonschema.isCompliant(value, schema)` answers with a Boolean
and `jsonschema.validate(value, schema)` with the validation report as an object:
`valid`, `truncated` and `errors`, each error with `valuePointer`, `schemaPointer`,
`reason` and, for an error in a variable schema, `variable` and `referencePointer`. Both
take an object of variable schemas as an optional third argument. A schema outside the
profile is an error of the call. So is a value that is invalid with the reason `DEPTH`,
`REGEX_LIMIT` or `REGEX_FAILURE`, so that a negated check cannot let a value through
that could not be checked. An undefined value is not compliant.

An enforced schema of a policy document is compiled once, when the document is loaded,
with the regex limits of the compiler options of the PDP. A document whose enforced
schema is outside the profile is refused. The PDP variables are its variable schemas,
so `sapl:variable:address` names the schema that the PDP variable `address` holds. A
subscription element that is valid makes the schema condition `true`, one that is
invalid makes it `false`, and one that is invalid with the reason `DEPTH`,
`REGEX_LIMIT` or `REGEX_FAILURE` makes it an error.

The SAPL editors propose the paths of schemas of the profile, with the PDP variables as
variable schemas.

## Vocabulary

* `true` and `{}` allow every JSON value within the limits. `false` allows none.
  All assertions at the same place apply together, including siblings of `$ref`.
  `allOf` takes a nonempty array of schemas. A value must satisfy each of them
  together with the schema that names them.
* The optional root `$schema` must be `https://json-schema.org/draft/2020-12/schema`.
  A root `$id` is a URI reference of RFC 3986 with no nonempty fragment. `$defs` maps names to
  schemas. `$comment` is a string for readers of the schema.
* `type` is a type name or a nonempty array of names. The names are `object`, `array`,
  `string`, `number`, `integer`, `boolean` and `null`. Every number with zero fractional
  part is an integer, including 1.0. There is no additional integer range restriction.
  `const` requires equality with one JSON value. `enum` requires membership in an array
  of JSON values. Duplicates make no difference. An empty array accepts nothing.
  Numbers compare by value, objects by fields in any order, arrays in order.
* `properties` maps field names to schemas. Fields are optional unless listed in
  `required`, an array of distinct strings. `additionalProperties` applies to every
  other field at this schema location. It defaults to true. Use false to close an
  object or a schema to constrain a map. `minProperties` and `maxProperties` count fields.
* `prefixItems` is a nonempty array of schemas for the prefix elements, one for each
  position from zero on. `items` is a schema for all remaining elements, default true.
  A prefix does not require its elements to exist. `minItems` and `maxItems` count elements.
* `minLength` and `maxLength` count Unicode code points. All size and length bounds
  are inclusive nonnegative integers. `pattern` searches anywhere in the string
  using Rust regex syntax. Use anchors to require a full match. The syntax differs
  from the ECMA-262 syntax that JSON Schema recommends, see
  [Patterns](#patterns).
* `format` names one of `date-time`, `date`, `time`, `uuid`, `ipv4` and `ipv6`. It is
  an assertion on strings. `date-time` requires an RFC 3339 calendar date, T, time
  with seconds, optional fractional seconds, and Z or a signed hh:mm offset.
  Lowercase t and z are allowed. `date` is the calendar date alone and `time` the
  time with its offset alone. The three accept what the time functions of SAPL
  read: an offset of at most 18 hours, at most nine fractional digits, and second
  60 at 23:59 UTC of any day. The validator does not consult a leap second table.
  `uuid` is the 8-4-4-4-12 layout of hexadecimal digits of any version. `ipv4` is
  four decimal octets without leading zeros. `ipv6` is an RFC 4291 address, which
  may compress zeros with `::` once and end in an IPv4 address, without a zone.
* `minimum` and `maximum` include the numeric bound. `exclusiveMinimum` and
  `exclusiveMaximum` exclude it. `multipleOf` takes a strictly positive decimal
  divisor. The remainder must be exactly zero.
* `title` and `description` take a string, `examples` an array, `default` any JSON value
  and `deprecated`, `readOnly` and `writeOnly` a Boolean. These annotations do not
  require, insert or change values.

## Three rules

1. A kind-specific keyword needs the matching `type` on that same schema object.
   A type array may include other kinds. Each constraint applies only to its kind.
   Both numeric types allow numeric keywords. A schema of `allOf` is a schema
   object of its own, so a kind-specific keyword in it needs a `type` there.
   Accepted example `{"type":["object","null"],"properties":{"name":{"type":"string"}}}`.
   Rejected example `{"properties":{"name":{"type":"string"}}}`.
2. Members of a type array, `anyOf` or `oneOf` have disjoint kinds. Integer and number
   share one kind. A union of schemas takes a nonempty array. Several members may
   allow objects if they have a tag field: a field that each of them requires and
   gives a different `const`, its tag value. The kind of a value selects the member,
   and for an object its tag value does. Both union keywords then give the same answer.
   A member names its tag field in `required` and gives it the `const` in `properties`.
   Both may also stand in a schema that the member refers to or holds in `allOf`.
   A `const` that comes from `additionalProperties` or from a union inside the member
   does not make a tag field. Of several `const` for the tag field the first in schema
   order is the tag value.
   Accepted example
   `{"oneOf":[{"type":"object","required":["k"],"properties":{"k":{"const":"file"}}},{"type":"object","required":["k"],"properties":{"k":{"const":"folder"}}}]}`.
   Rejected example `{"anyOf":[{"type":"integer"},{"type":"number"}]}`.
3. Every recursion must enter a field or array element. References, `allOf` and
   unions alone cannot form a cycle, even across variable schemas.
   Accepted example `{"type":"array","items":{"$ref":"#"}}`.
   Rejected example `{"$defs":{"loop":{"$ref":"#"}},"$ref":"#/$defs/loop"}`.

## References

`$ref` accepts exactly four forms. `#` is the root reference. It names the root of the
document that holds it. `#/$defs/address` selects a definition at that root. Escape a
tilde as `~0` and a slash as `~1` in a JSON Pointer name, then apply URI fragment encoding.
`sapl:variable:customer` selects the variable schema stored under `customer` in the
given variables. `sapl:variable:customer#/$defs/address` selects one of its root
definitions. A variable schema with a schema ID must have the URI of its variable as
that ID. Missing names, variables that hold no schema, anchors, other pointers and
other URIs fail compilation. `$id` and `$ref` are URI references of RFC 3986, as JSON
Schema 2020-12 requires, so a text with a character outside ASCII is none. A definition
whose name has such characters is referenced with the percent escapes of their UTF-8
bytes, such as `#/$defs/caf%C3%A9`. Variable schemas are resolved once during compilation.
A local reference in a variable schema stays in that variable schema.

## Checking schemas in an editor

The module ships [a meta-schema](src/main/resources/io/sapl/schema/profile/5.0.0/sapl-schema-profile.schema.json)
at `io/sapl/schema/profile/5.0.0/sapl-schema-profile.schema.json`. The folder
names the SAPL version whose profile the file states. Associate it with schema
files in an editor that understands JSON Schema 2020-12. Its schema ID
is `https://sapl.io/schemas/5.0.0/sapl-schema-profile.schema.json`. A policy schema
may omit `$schema`. If present, it must still name the standard 2020-12 dialect
given above. Do not put the schema ID of the meta-schema in that field.

The meta-schema checks the closed vocabulary, keyword value shapes, root-only
declarations, the four reference forms, the format names and rule 1. It also
detects duplicate type names and the combination of `integer` and `number`
in a type array. So it states the rules on the form of a schema.
**Compilation is authoritative.** The following rules are about what a schema
means, and only the compiler checks them.

* The compiler determines the kinds of union members through references, literal
  constraints and nested unions. It checks that the kinds are disjoint and that
  members allowing objects have a tag field with pairwise different tag values,
  including tag values that are arrays or objects.
* It verifies URI syntax as `java.net.URI` reads it, which differs from RFC 3986 in
  places: a scheme with nothing behind it such as `x:` is rejected, and letters outside
  ASCII and square brackets in a fragment are accepted. It decodes percent escapes as
  strict UTF-8 for definition names, checks JSON Pointer tokens after decoding, looks up
  definitions and variables, compiles the variable schemas and checks their schema IDs.
  The meta-schema
  screens the spelling of references. Ordinary tools can treat `format` on a URI
  as an annotation.
* The compiler rejects cycles of references, `allOf` or unions without a field or an
  element, including cycles across variable schemas. It compiles each Rust pattern
  and enforces the limits of schema nodes and schema values and the regex limits.
* SAPL undefined, errors and Java null cannot be represented in a JSON document.
  The compiler rejects them in schemas. Checks on a value, including the
  formats, the depth limit and the limit of searched bytes, run during validation.
  The error limit applies when the report is built.

## Limits and differences from general 2020-12 tools

The vocabulary is closed. In particular there is no `not`, `if`, `then`,
`else`, `patternProperties`, `propertyNames`, `dependentSchemas`, `dependentRequired`,
`unevaluatedProperties`, `unevaluatedItems`, `contains`, `minContains`, `maxContains`,
`uniqueItems`, `$anchor`, `$dynamicRef`, `$dynamicAnchor` or `$vocabulary`.
The explicit type, disjoint union and recursion rules restrict legal schemas.
The variable URI convention replaces general reference loading. Every format
is an assertion, and the formats of dates and times follow the SAPL time functions
where RFC 3339 allows more. Pattern syntax and resource limits follow SAPL.

| Limit in SchemaLimits | Default | Effect of exceeding it |
| --- | ---: | --- |
| Depth of a value, root at level zero | 256 | Invalid value |
| Schema nodes including roots, references and definitions | 10000 | Compilation fails |
| JSON values of the schema and of the referenced variable schemas, including literals and annotations | 100000 | Compilation fails |
| Errors per report | 100 | Report marks omitted errors |
| Pattern UTF-8 bytes | 1024 | Compilation fails |
| Regex nesting levels | 64 | Compilation fails |
| Compiled regex bytes | 262144 | Compilation fails |
| Lazy DFA cache bytes | 2097152 | Bounds the regex engine cache |
| Searched text UTF-8 bytes | 65536 | Invalid value |

A validation error carries JSON Pointers into the value and into the schema or the
variable schema that holds the violated keyword. For a variable schema it also names
the variable and the pointer of the first reference in the schema that leads to it.
Of several references to a variable the first one is the one nearest to the root of
the schema, with the fewest schemas between the root and the reference, and of several
equally near ones the one that comes first in schema order.
The root pointer is the empty string.

A value is checked as the tree that its JSON text would be. A SAPL value that holds
the same array or object in several places is checked once for each of these places.
The work of a validation is the number of values times the keywords that apply to each
of them. No limit bounds this product. For a schema written by the policy author it
grows with the size of the value only. A schema taken from data at run time, such as
from a subscription or an attribute, lets the sender of that data choose both factors.

### Patterns

JSON Schema recommends the regular expressions of ECMA-262. `pattern` takes the Rust
regex syntax of the SAPL regex functions instead, which searches in linear time. A
pattern written for another validator can fail compilation or mean something else:

* Look-ahead, look-behind and backreferences do not exist. Neither do the control
  escapes `\cA` to `\cZ` and the empty classes `[]` and `[^]`. Such a pattern fails
  compilation.
* `\d` and `\w` cover all of Unicode, so `\d` matches the digit U+0663 too. In
  ECMA-262 they cover ASCII only. Write `[0-9]` for the ASCII digits.
* Inside a character class `&&` intersects two classes and `[[:alpha:]]` names a
  POSIX class. In ECMA-262 these characters stand for themselves.
* Rust has syntax that ECMA-262 lacks, for example the inline flag `(?i)`. A schema
  that uses it is not portable to other validators.

Both search anywhere in the string, and in both `^` and `$` match only at its start
and its end unless the pattern sets the multi-line flag `(?m)`.

A string that is no well-formed Unicode text, for example one with an unpaired
surrogate, cannot be searched. It is invalid with the reason `REGEX_FAILURE`. A
string longer than the limit of searched bytes is invalid with `REGEX_LIMIT`. A string
that is both can be invalid with either reason.

## Proposals

`Schema.proposals` lists the paths a schema describes for an editor. It adds `.field`
or `[]` to the given path prefix. It quotes names containing spaces and escapes
special characters as the SAPL editor does. Each field or element costs one level of
the requested maximum of path levels. A reference costs none. A negative maximum is
refused.

A path exists for a named field and for the elements of an array. A field is named by
`properties` or by `required`. `additionalProperties` alone names no field, so a
field that only it allows has no path. Neither has a field or an element inside a
value of `const` or `enum`.

| Method | Paths |
| --- | --- |
| `proposals(pathPrefix, maxPathDepthLevels)` | The first 100 |
| `proposals(pathPrefix, maxPathDepthLevels, maxProposals)` | The first `maxProposals` |
| `allProposals(pathPrefix, maxPathDepthLevels)` | All of them |

The search ends at the first path that finds no room, so its work and its storage
follow the paths that are listed and the schemas that hold for them. The result then
carries the truncation flag. Its
paths are those that `allProposals` starts with. One of its proposals can lack a
kind or the description that a schema behind the end of the search gives its path.
The number of all paths can grow with every level of a schema that refers to itself.

The paths come in schema order: the order in which the keywords were written, with
the paths of a referenced schema in the place of the reference. The elements of an
array come in the order of their positions. A path that several schemas lead to is
listed once, where it first occurs. Below a field or an element that every member of a
union constrains, the paths come in the place of the union. Prefix elements, remaining
elements and the members of a union share a path. Its proposal merges the kinds of
alternatives, intersects the kinds of schemas that hold together and keeps the first
description. A schema without a description takes the first one among the schema it
refers to, the schemas of its `allOf` and the members of its unions.

Schemas hold together for a field or an element all the way down: the schema that
`properties` gives a field, `additionalProperties` of every schema of the same value
that does not list the field, and the schemas that a reference or `allOf` adds. A
schema that holds a union and the members of the union constrain the same fields and
elements, so a kind is listed only if the schema and at least one member allow it. A
union inside a member counts in the same way.

The kinds of a path are a superset: a valid value has no kind at a listed path that
the proposal lacks. A member allows a field that it does not list through its
`additionalProperties`. A field that one member lists therefore has every kind if
another member is an open object. What lies below such a field is open as well: every
path below it has every kind. The same holds below a field that
`additionalProperties` of another alternative allows as an object or an array, and
below elements that another alternative leaves unconstrained. A kind can be listed
that only the combination of several unions excludes. `maxItems` is honoured, also
that of another schema for the same array: an array that it keeps empty has no element
path, and a prefix element at or beyond it is not listed.
