/*
 * Copyright (C) 2017-2026 Dominic Heutelbeck (dominic@heutelbeck.com)
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.sapl.functions.libraries;

import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.compiler.util.LinearRegex;
import io.sapl.schema.InvalidSchemaException;
import io.sapl.schema.Schema;
import io.sapl.schema.SchemaLimits;
import io.sapl.schema.ValidationError;
import io.sapl.schema.ValidationReason;
import io.sapl.schema.ValidationReport;
import lombok.val;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * Tests values against schemas of the
 * <a href="https://sapl.io/schemas/5.0.0/sapl-schema-profile.schema.json">SAPL profile of JSON Schema 2020-12</a>.
 */
@FunctionLibrary(name = SchemaValidationLibrary.NAME, description = SchemaValidationLibrary.DESCRIPTION, libraryDocumentation = SchemaValidationLibrary.DOCUMENTATION)
public class SchemaValidationLibrary {

    public static final String NAME          = "jsonschema";
    public static final String DESCRIPTION   = "This library contains the functions for testing the compliance of a value with a JSON schema.";
    public static final String DOCUMENTATION = """
            # JSON Schema Validation

            Test values against schemas of the
            [SAPL profile of JSON Schema 2020-12](https://sapl.io/schemas/5.0.0/sapl-schema-profile.schema.json).
            `isCompliant` answers with a Boolean, `validate` with a report that locates
            every error. Both take an optional object of variable schemas that the schema
            references.

            | Need                                  | Function                                  | Returns |
            |---------------------------------------|-------------------------------------------|---------|
            | Pass or fail                          | `isCompliant(value, schema)`              | Boolean |
            | Pass or fail with variable schemas    | `isCompliant(value, schema, schemas)`     | Boolean |
            | Errors with locations                 | `validate(value, schema)`                 | object  |
            | Errors with locations and variables   | `validate(value, schema, schemas)`        | object  |

            ## Simple Validation

            ```sapl
            policy "validate request body"
            permit
                action == "api:create";
                var bodySchema = {
                    "type": "object",
                    "required": ["name"],
                    "properties": {
                        "name": { "type": "string", "minLength": 1 },
                        "age":  { "type": "integer", "minimum": 0 }
                    }
                };
                jsonschema.isCompliant(resource.body, bodySchema);
            ```

            `{"name": "Alice", "age": 30}` is compliant, `{"age": 30}` is not.

            ## Variable Schemas

            A schema references another schema by the name it has in the object of
            variable schemas: `sapl:variable:address` names the schema stored under
            `address`, and `sapl:variable:address#/$defs/zip` one of its root
            definitions.

            ```sapl
            policy "validate with shared schemas"
            permit
                var addressSchema = {
                    "type": "object",
                    "required": ["city", "zip"],
                    "properties": {
                        "city": { "type": "string" },
                        "zip":  { "type": "string", "pattern": "^[0-9]{5}$" }
                    }
                };
                var orderSchema = {
                    "type": "object",
                    "properties": { "shipping": { "$ref": "sapl:variable:address" } }
                };
                jsonschema.isCompliant(resource.order, orderSchema, { "address": addressSchema });
            ```

            ## Validation Reports

            `validate` returns `{"valid": ..., "truncated": ..., "errors": [...]}`. Each
            error has `valuePointer`, a JSON Pointer into the value, `schemaPointer`, a
            JSON Pointer to the violated keyword, and `reason`, the name of the violated
            rule, such as `TYPE`, `REQUIRED`, `PATTERN` or `FALSE_SCHEMA`. An error
            in a variable schema also has `variable`, the name of the variable schema
            that `schemaPointer` points into, and `referencePointer`, the JSON Pointer of
            the first reference in the schema that leads to it. A report holds at most
            100 errors. `truncated` is `true` if it leaves errors out.

            ```sapl
            policy "reject with details"
            deny
                action == "submit";
                var result = jsonschema.validate(resource.form, resource.formSchema);
                !result.valid;
            obligation
                { "type": "validationError", "errors": result.errors }
            ```

            `{"zip": "ABC"}` against a schema whose `zip` has the pattern `^[0-9]{5}$`
            gives the error `{"valuePointer": "/zip", "schemaPointer":
            "/properties/zip/pattern", "reason": "PATTERN"}`.

            An undefined value is not compliant. Its report has one error with the
            reason `NON_JSON`. An error as the value is the result of both functions.

            ## Errors

            A schema outside the profile is an error of the call, whatever the value,
            and so is a variable schema it references. The same holds for a reference
            to a variable schema that is not given.

            A value that a limit keeps from being checked is an error, never a value that
            is not compliant, so that a negated check cannot let it through. That is a
            value nested deeper than 256 levels, a text longer than 65536 bytes of UTF-8
            that a pattern would search, and a text that is no well-formed Unicode text,
            such as one with an unpaired surrogate, that a pattern would search.

            ## The Profile

            A schema follows JSON Schema 2020-12 with a closed vocabulary. The checks of
            the profile happen before the value is looked at, so a schema that is
            accepted for one value is accepted for every value.

            Vocabulary:

            * `true` and `{}` allow every value, `false` none.
            * `$schema`, only at the root and only `https://json-schema.org/draft/2020-12/schema`.
              `$id` only at the root. `$defs`, `$comment`, `$ref` and `allOf`.
            * `type` with a name or a nonempty array of names among `object`, `array`,
              `string`, `number`, `integer`, `boolean` and `null`. Every number with zero
              fractional part is an integer. `const` and `enum`.
            * `properties`, `required`, `additionalProperties`, `minProperties` and
              `maxProperties`.
            * `prefixItems`, `items`, `minItems` and `maxItems`.
            * `minLength` and `maxLength`, counted in Unicode code points, `pattern` and
              `format`.
            * `minimum`, `maximum`, `exclusiveMinimum`, `exclusiveMaximum` and `multipleOf`.
            * `anyOf` and `oneOf`.
            * The annotations `title`, `description`, `examples`, `default`, `deprecated`,
              `readOnly` and `writeOnly`.

            Any other keyword is refused. In particular there is no `not`, `if`, `then`,
            `else`, `patternProperties`, `propertyNames`, `dependentSchemas`,
            `dependentRequired`, `unevaluatedProperties`, `unevaluatedItems`, `contains`,
            `minContains`, `maxContains`, `uniqueItems`, `$anchor`, `$dynamicRef`,
            `$dynamicAnchor` and `$vocabulary`. Drafts other than 2020-12 are refused.

            Three rules restrict the schemas:

            1. A keyword of one kind of value needs the matching `type` in the same schema
               object: `{"type": "string", "minLength": 1}` and not `{"minLength": 1}`.
            2. The members of a type array, `anyOf` or `oneOf` allow disjoint kinds of
               values, so the kind of a value selects the member. `integer` and `number`
               are one kind. Several members may allow objects if each requires the same
               tag field and gives it a different `const`. Then `anyOf` and `oneOf` give
               the same answer.
            3. Every recursion enters a field or an array element:
               `{"type": "array", "items": {"$ref": "#"}}` is accepted, a reference that
               leads back to its own schema without entering the value is not.

            References take four forms: `#`, `#/$defs/name`, `sapl:variable:name` and
            `sapl:variable:name#/$defs/name`. No other reference is resolved, and nothing
            is loaded from a file or the network.

            `format` is an assertion on strings and names one of `date-time`, `date`,
            `time`, `uuid`, `ipv4` and `ipv6`. The formats of dates and times accept what
            the `time` functions read. Any other format is refused.

            ## Patterns

            `pattern` uses the syntax of the Rust regex crate
            (https://docs.rs/regex/1.13.2/regex/#syntax), as the operator `=~` does, and
            searches in time linear in the length of the text. A pattern matches if it
            matches any part of the text. Anchor it with `^` and `$` to match the whole
            text. Look-around and backreferences do not exist, `\\d` and `\\w` follow
            Unicode. A schema with a pattern the regex engine refuses is an error, even if
            the value never reaches the pattern. A rule written with look-ahead is
            written as several patterns under `allOf` instead:
            `{"type": "string", "minLength": 12, "allOf": [{"type": "string", "pattern": "[0-9]"}, {"type": "string", "pattern": "[A-Z]"}]}`.

            ## Limits

            | Limit                                                  | Value   | Beyond it          |
            |--------------------------------------------------------|---------|--------------------|
            | Depth of a value                                       | 256     | Error of the call  |
            | Schema objects, references and definitions             | 10000   | Error of the call  |
            | JSON values of the schema and its variable schemas     | 100000  | Error of the call  |
            | Errors in a report                                     | 100     | `truncated`        |
            | Length of a pattern in UTF-8 bytes                     | 1024    | Error of the call  |
            | Length of a searched text in UTF-8 bytes               | 65536   | Error of the call  |
            """;

    static final String ERROR_INVALID_SCHEMA  = "The schema is invalid: %s";
    static final String ERROR_VALUE_UNCHECKED = "The value at '%s' was not checked against the keyword at '%s' because of the limit %s.";

    private static final String RETURNS_BOOLEAN = """
            {
                "type": "boolean"
            }
            """;

    private static final String RETURNS_REPORT = """
            {
                "type": "object",
                "required": ["valid", "truncated", "errors"],
                "properties": {
                    "valid": {
                        "type": "boolean",
                        "description": "Whether the value is compliant with the schema."
                    },
                    "truncated": {
                        "type": "boolean",
                        "description": "Whether the report leaves errors out."
                    },
                    "errors": {
                        "type": "array",
                        "description": "The validation errors, empty if the value is compliant.",
                        "items": {
                            "type": "object",
                            "required": ["valuePointer", "schemaPointer", "reason"],
                            "properties": {
                                "valuePointer": {
                                    "type": "string",
                                    "description": "The JSON Pointer of the invalid part of the value."
                                },
                                "schemaPointer": {
                                    "type": "string",
                                    "description": "The JSON Pointer of the violated keyword."
                                },
                                "reason": {
                                    "type": "string",
                                    "description": "The name of the violated rule."
                                },
                                "variable": {
                                    "type": "string",
                                    "description": "The variable schema that holds the violated keyword."
                                },
                                "referencePointer": {
                                    "type": "string",
                                    "description": "The JSON Pointer of the reference that leads to the variable schema."
                                }
                            }
                        }
                    }
                }
            }
            """;

    private static final String FIELD_ERRORS            = "errors";
    private static final String FIELD_REASON            = "reason";
    private static final String FIELD_REFERENCE_POINTER = "referencePointer";
    private static final String FIELD_SCHEMA_POINTER    = "schemaPointer";
    private static final String FIELD_TRUNCATED         = "truncated";
    private static final String FIELD_VALID             = "valid";
    private static final String FIELD_VALUE_POINTER     = "valuePointer";
    private static final String FIELD_VARIABLE          = "variable";

    private static final Set<ValidationReason> LIMIT_REASONS = EnumSet.of(ValidationReason.DEPTH,
            ValidationReason.REGEX_FAILURE, ValidationReason.REGEX_LIMIT);

    private static final SchemaLimits LIMITS = limitsOfFunctions();

    @Function(docs = """
            ```isCompliant(value, schema)```: Tests whether the `value` is compliant with the
            `schema`, a schema of the
            [SAPL profile of JSON Schema 2020-12](https://sapl.io/schemas/5.0.0/sapl-schema-profile.schema.json). Returns `true` or
            `false`. An undefined value is not compliant. A schema outside the profile, and a
            value that a limit keeps from being checked, are errors.

            **Example:**
            ```sapl
            policy "example"
            permit
              jsonschema.isCompliant(true, { "type": "boolean" }) == true;
              jsonschema.isCompliant(123, { "type": "boolean" }) == false;
            ```
            """, schema = RETURNS_BOOLEAN)
    public static Value isCompliant(Value value, Value schema) {
        return isCompliant(value, schema, Value.EMPTY_OBJECT);
    }

    @Function(docs = """
            ```isCompliant(value, schema, OBJECT schemas)```: Tests whether the `value` is
            compliant with the `schema`. A reference `sapl:variable:name` in the schema names
            the schema stored under `name` in `schemas`. Returns `true` or `false`.

            **Example:**
            ```sapl
            policy "example"
            permit
              var schemas = { "id": { "type": "string", "format": "uuid" } };
              jsonschema.isCompliant(
                  { "owner": "0b3e7a52-3f2c-4c1e-9a4f-6f0d1b2c3d4e" },
                  { "type": "object", "properties": { "owner": { "$ref": "sapl:variable:id" } } },
                  schemas) == true;
            ```
            """, schema = RETURNS_BOOLEAN)
    public static Value isCompliant(Value value, Value schema, ObjectValue schemas) {
        if (value instanceof ErrorValue) {
            return value;
        }
        if (schema instanceof ErrorValue) {
            return schema;
        }
        try {
            val compiled = Schema.compile(schema, schemas, LIMITS);
            if (compiled.isValid(value)) {
                return Value.TRUE;
            }
            return firstUncheckedError(compiled.validate(value)).orElse(Value.FALSE);
        } catch (InvalidSchemaException e) {
            return Value.error(ERROR_INVALID_SCHEMA, e.getMessage());
        }
    }

    @Function(docs = """
            ```validate(value, schema)```: Validates the `value` against the `schema` and
            returns a report: `{"valid": Boolean, "truncated": Boolean, "errors": [...]}`.
            Each error has `valuePointer`, `schemaPointer` and `reason`. A schema outside the
            profile, and a value that a limit keeps from being checked, are errors.

            **Example:**
            ```sapl
            policy "example"
            permit
              var report = jsonschema.validate({ "name": "" },
                  { "type": "object", "properties": { "name": { "type": "string", "minLength": 1 } } });
              report.errors[0].reason == "MIN_LENGTH";
            ```
            """, schema = RETURNS_REPORT)
    public static Value validate(Value value, Value schema) {
        return validate(value, schema, Value.EMPTY_OBJECT);
    }

    @Function(docs = """
            ```validate(value, schema, OBJECT schemas)```: Validates the `value` against the
            `schema` with the variable schemas in `schemas` and returns a report. An error in a
            variable schema also has `variable` and `referencePointer`.

            **Example:**
            ```sapl
            policy "example"
            permit
              var report = jsonschema.validate({ "owner": 1 },
                  { "type": "object", "properties": { "owner": { "$ref": "sapl:variable:id" } } },
                  { "id": { "type": "string" } });
              report.errors[0].variable == "id";
            ```
            """, schema = RETURNS_REPORT)
    public static Value validate(Value value, Value schema, ObjectValue schemas) {
        if (value instanceof ErrorValue) {
            return value;
        }
        if (schema instanceof ErrorValue) {
            return schema;
        }
        try {
            val report = Schema.compile(schema, schemas, LIMITS).validate(value);
            return firstUncheckedError(report).orElseGet(() -> reportOf(report));
        } catch (InvalidSchemaException e) {
            return Value.error(ERROR_INVALID_SCHEMA, e.getMessage());
        }
    }

    private static Optional<Value> firstUncheckedError(ValidationReport report) {
        return report.errors().stream().filter(error -> LIMIT_REASONS.contains(error.reason())).findFirst()
                .map(error -> Value.error(ERROR_VALUE_UNCHECKED, error.valuePointer(), error.schemaPointer(),
                        error.reason()));
    }

    private static Value reportOf(ValidationReport report) {
        val errors = ArrayValue.builder();
        for (val error : report.errors()) {
            errors.add(errorOf(error));
        }
        return ObjectValue.builder().put(FIELD_VALID, Value.of(report.isValid()))
                .put(FIELD_TRUNCATED, Value.of(report.isTruncated())).put(FIELD_ERRORS, errors.build()).build();
    }

    private static Value errorOf(ValidationError error) {
        val builder          = ObjectValue.builder().put(FIELD_VALUE_POINTER, Value.of(error.valuePointer()))
                .put(FIELD_SCHEMA_POINTER, Value.of(error.schemaPointer()))
                .put(FIELD_REASON, Value.of(error.reason().name()));
        val variable         = error.variable();
        val referencePointer = error.referencePointer();
        if (variable != null) {
            builder.put(FIELD_VARIABLE, Value.of(variable));
        }
        if (referencePointer != null) {
            builder.put(FIELD_REFERENCE_POINTER, Value.of(referencePointer));
        }
        return builder.build();
    }

    private static SchemaLimits limitsOfFunctions() {
        val defaults = SchemaLimits.defaults();
        return new SchemaLimits(defaults.maxValueDepthLevels(), defaults.maxSchemaNodes(), defaults.maxSchemaValues(),
                defaults.maxErrors(), LinearRegex.LIMITS);
    }
}
