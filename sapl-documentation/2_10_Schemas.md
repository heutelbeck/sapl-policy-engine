---
layout: default
title: Schemas
parent: The SAPL Policy Language
nav_order: 110
---

## Schemas for Authorization Subscriptions

SAPL allows predefined structure for authorization subscription elements using the [SAPL profile](https://sapl.io/schemas/5.0.0/sapl-schema-profile.schema.json) of [JSON Schema](https://json-schema.org/) 2020-12. Schemas serve three purposes:

- Defining the contract between PEP and PDP for the structure of authorization subscriptions
- Enforcing that contract at evaluation time, making non-compliant subscriptions automatically inapplicable
- Enabling richer code completion in SAPL editors based on the known structure

### Schema Syntax

Schema statements are declared after any [imports](2_9_Imports.md) and before the policy or policy set. Each schema targets one subscription element:

```
<subscription-element> schema <expression>
<subscription-element> enforced schema <expression>
```

Where `<subscription-element>` is `subject`, `action`, `resource`, or `environment`, and `<expression>` is a SAPL expression evaluating to a JSON Schema object.

**Enforced vs. non-enforced:** Without `enforced`, the schema is used only by SAPL editors for code completion. With `enforced`, the engine implicitly adds schema validation to the document's applicability check. If an explicit target expression is also present, both the explicit target and the schema validation must hold for the document to be applicable.

**Multiple schemas:** A subscription element may have more than one schema statement. When enforcing, the element is valid if it satisfies at least one of the provided schemas.

**Multiple elements:** When schemas are enforced for more than one subscription element, each of these elements must be valid. The elements combine like conditions joined by AND: an element that is not valid makes the document not applicable, even if the validation of another element is an error.

**Restrictions:** Schema expressions must not contain attribute finder expressions (`<attribute.name>`) since schemas are evaluated at compile time without access to external data sources. Every schema of a document is compiled once, when the document is loaded: an enforced schema, a schema that only serves the editors, and the schemas of variable definitions. A document with a schema that is no constant object or no schema of the profile is refused when it is loaded, whatever the subscriptions are.

**Variable schemas:** A schema references a schema held by a PDP variable as `sapl:variable:name`, and one of its root definitions as `sapl:variable:name#/$defs/definition`. No other reference leaves the schema, and nothing is loaded from a file or the network. PDP variables are part of the [PDP configuration](../2_2_PDPConfiguration/#variables) and are not to be confused with the `environment` object in the authorization subscription. With the PDP variable

```json
"variables": {
    "address": {
        "type": "object",
        "required": ["city"],
        "properties": { "city": { "type": "string" }, "zip": { "type": "string" } }
    }
}
```

this statement demands a shipping address of that form:

```
resource enforced schema {
    "type": "object",
    "properties": { "shipping": { "$ref": "sapl:variable:address" } }
}
```

A PDP variable that no schema references is not read as a schema. A referenced PDP variable that holds no schema of the profile makes the document refused when it is loaded, and so does a reference to a PDP variable that does not exist.

### Variable Schemas

Schemas can also be attached to variable definitions for IDE support. Like a schema statement, each of them is a schema of the profile, or the document is refused when it is loaded. These schemas are not enforced at runtime but enable code completion for the variable's value:

```sapl
var account = resource.account schema {
    "type": "object",
    "properties": {
        "balance": { "type": "number" },
        "owner": { "type": "string" }
    }
};
```

Multiple schemas can be attached to a single variable, separated by commas:

```sapl
var data = resource.payload schema { "type": "object" }, { "type": "array" };
```

### Example

The following policy uses an enforced schema to ensure that the subject contains the expected fields:

```sapl
subject enforced schema {
    "type": "object",
    "required": ["username", "role"],
    "properties": {
        "username": { "type": "string" },
        "role": {
            "type": "string",
            "enum": ["admin", "user", "guest"]
        }
    }
}

policy "admin access"
permit
    subject.role == "admin";
```

A compliant authorization subscription:

```json
{
    "subject": { "username": "alice", "role": "admin" },
    "action": "read",
    "resource": "dashboard"
}
```

This subscription matches the schema (both required fields present, `role` is a valid enum value), so the policy is evaluated normally and returns `PERMIT`.

A non-compliant authorization subscription:

```json
{
    "subject": { "username": "bob" },
    "action": "read",
    "resource": "dashboard"
}
```

This subscription fails schema validation (missing required field `role`), so the document is not applicable regardless of whether the policy body would match. The engine returns `NOT_APPLICABLE`.

### The Profile

A schema follows JSON Schema 2020-12 with a closed vocabulary, so that a schema means the same in every SAPL engine and can be checked before any subscription arrives. The documentation of the `jsonschema` function library lists it in full. In short:

- Accepted keywords: `$schema` naming 2020-12, `$id` at the root, `$defs`, `$comment`, `$ref`, `allOf`, `anyOf`, `oneOf`, `type`, `const`, `enum`, the keywords of numbers, texts, arrays and objects except the ones below, `format`, `title`, `description`, `default`, `examples`, `deprecated`, `readOnly` and `writeOnly`.
- Refused: other drafts, `not`, `if`, `then`, `else`, `contains`, `minContains`, `maxContains`, `uniqueItems`, `patternProperties`, `propertyNames`, `dependentRequired`, `dependentSchemas`, `unevaluatedProperties`, `unevaluatedItems`, `$anchor`, `$dynamicRef`, `$dynamicAnchor`, `$vocabulary` and every unknown keyword.
- A keyword of one kind of value needs the matching `type` in the same schema object: `{"type": "string", "minLength": 1}`, not `{"minLength": 1}`.
- The members of a type array, `anyOf` or `oneOf` allow disjoint kinds of values, `integer` and `number` being one kind. Several members may allow objects if each requires the same tag field and gives it a different `const`.
- Every recursion enters a field or an array element: `{"type": "array", "items": {"$ref": "#"}}` is accepted, `{"$ref": "#"}` is not.
- `format` is an assertion and names one of `date-time`, `date`, `time`, `uuid`, `ipv4` and `ipv6`.
- `$id` and `$ref` are URI references of RFC 3986, as JSON Schema 2020-12 requires, so they hold ASCII characters only. A definition whose name has other characters is referenced with the percent escapes of their UTF-8 bytes: the definition `café` is `#/$defs/caf%C3%A9`.

A subscription element nested deeper than 256 levels is an error of the validation, never an element that is valid or not valid.

### Patterns in Schemas

The `pattern` keyword uses the [regular expressions](../2_7_Expressions/#regular-expressions) of SAPL in the syntax of the `regex` crate, not the ECMA-262 syntax the JSON Schema specification names, so matching stays linear in time. A pattern matches if it matches any part of the text. Anchor it with `^` and `$` to match the whole text.

A rule written with look-ahead is written as several patterns under `allOf` instead. `"pattern": "^(?=.*[0-9])(?=.*[A-Z]).{12,}$"` becomes:

```json
{
    "type": "string",
    "minLength": 12,
    "allOf": [
        { "type": "string", "pattern": "[0-9]" },
        { "type": "string", "pattern": "[A-Z]" }
    ]
}
```

A schema with a pattern the regex engine refuses never lets a subscription through, even if the subscription never reaches the pattern. An enforced schema statement with such a pattern is refused when the policy is compiled, and the functions of the `jsonschema` library return an error. Both name the reason.

A text longer than the text limit of the compiler options that a pattern would search is an error of the validation, never a text that matches or does not match. So is a text that is no well-formed Unicode text, such as one with an unpaired surrogate, that a pattern would search.
