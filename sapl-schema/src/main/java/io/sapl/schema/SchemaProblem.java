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
package io.sapl.schema;

/**
 * Why a schema cannot be compiled. The exception locates the problem with a
 * JSON Pointer.
 * <p>
 * A problem that is described as an excluded keyword says that the schema uses
 * a keyword of JSON Schema that the profile leaves out. The pointer names that
 * keyword.
 */
public enum SchemaProblem {
    /**
     * Several members of a union allow objects, and they have no tag field: a field that each of them requires and
     * gives a different const.
     */
    AMBIGUOUS_TAG,
    /** Excluded keyword {@code $anchor}. */
    ANCHOR,
    /** Excluded keyword {@code contains}. */
    CONTAINS,
    /** Excluded keyword {@code dependentRequired}. */
    DEPENDENT_REQUIRED,
    /** Excluded keyword {@code dependentSchemas}. */
    DEPENDENT_SCHEMAS,
    /** {@code $schema} names another dialect than JSON Schema 2020-12, or it stands below the root of a document. */
    DIALECT,
    /** {@code required} lists a name twice. The pointer names the second one. */
    DUPLICATE_REQUIRED,
    /** Excluded keyword {@code $dynamicAnchor}. */
    DYNAMIC_ANCHOR,
    /** Excluded keyword {@code $dynamicRef}. */
    DYNAMIC_REF,
    /** Excluded keyword {@code else}. */
    ELSE,
    /** The array of schemas at {@code allOf}, {@code anyOf}, {@code oneOf} or {@code prefixItems} is empty. */
    EMPTY_SCHEMA_ARRAY,
    /** The keyword needs an array as its value. */
    EXPECTED_ARRAY,
    /** The keyword needs a Boolean as its value. */
    EXPECTED_BOOLEAN,
    /** The keyword needs a number as its value. */
    EXPECTED_NUMBER,
    /** The keyword needs an object as its value. */
    EXPECTED_OBJECT,
    /** The keyword needs a string as its value. */
    EXPECTED_STRING,
    /** The schema ID of a variable schema differs from the URI of its variable. */
    ID_MISMATCH,
    /** Excluded keyword {@code if}. */
    IF,
    /** {@code multipleOf} is not positive. */
    INVALID_DIVISOR,
    /** The schema ID is no URI reference, or it has a nonempty fragment. */
    INVALID_ID,
    /** {@code pattern} is no regular expression of the Rust regex syntax, or it exceeds the regex limits. */
    INVALID_PATTERN,
    /**
     * {@code $ref} is none of the supported forms: the root reference {@code #}, a definition directly below a root, or
     * a variable URI with or without such a definition.
     */
    INVALID_REFERENCE,
    /** The bound of a size is no nonnegative integer. */
    INVALID_SIZE,
    /** {@code type} is neither a type name nor a nonempty array of type names. */
    INVALID_TYPE,
    /** Excluded keyword {@code maxContains}. */
    MAX_CONTAINS,
    /** Excluded keyword {@code minContains}. */
    MIN_CONTAINS,
    /**
     * The keyword constrains values of one kind, and the {@code type} keyword of the same schema does not name that
     * kind.
     */
    MISSING_TYPE,
    /** {@code $id} stands below the root of a document. */
    NESTED_ID,
    /** The schema and the variable schemas it references have more schema locations than the limit allows. */
    NODE_LIMIT,
    /**
     * The schema or a variable schema holds a non-JSON value: an undefined value, an error or Java null, or an object
     * with a null name.
     */
    NON_JSON,
    /** Excluded keyword {@code not}. */
    NOT,
    /** A value at the place of a schema is neither an object nor a Boolean. */
    NOT_SCHEMA,
    /**
     * Two members of a union allow the same kind other than object, or {@code type} names a kind twice. Members need
     * disjoint kinds, apart from objects with a tag field.
     */
    OVERLAPPING_KINDS,
    /** Excluded keyword {@code patternProperties}. */
    PATTERN_PROPERTIES,
    /** Excluded keyword {@code propertyNames}. */
    PROPERTY_NAMES,
    /**
     * A schema describes a value through itself: a chain of references, schemas of allOf and union members leads back
     * to it without entering a field or an element.
     */
    REFERENCE_CYCLE,
    /** Excluded keyword {@code then}. */
    THEN,
    /** Excluded keyword {@code unevaluatedItems}. */
    UNEVALUATED_ITEMS,
    /** Excluded keyword {@code unevaluatedProperties}. */
    UNEVALUATED_PROPERTIES,
    /** Excluded keyword {@code uniqueItems}. */
    UNIQUE_ITEMS,
    /** {@code $ref} names a definition that the root of the document does not have. */
    UNKNOWN_DEFINITION,
    /** The keyword is not part of JSON Schema 2020-12 as the profile knows it. */
    UNKNOWN_KEYWORD,
    /** {@code $ref} names a variable that was not given to the compilation. */
    UNKNOWN_VARIABLE,
    /** {@code format} names a format outside the profile. */
    UNSUPPORTED_FORMAT,
    /** The schema and the variable schemas it references hold more JSON values than the limit allows. */
    VALUE_LIMIT,
    /** Excluded keyword {@code $vocabulary}. */
    VOCABULARY
}
