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
 * Why a value is invalid. A reason named after a keyword says that the
 * assertion of that keyword failed. The other reasons are described at their
 * constant.
 */
public enum ValidationReason {
    /** See {@code const}. */
    CONST,
    /** The value is nested deeper than the limit of value depth levels allows. */
    DEPTH,
    /** See {@code enum}. */
    ENUM,
    /** See {@code exclusiveMaximum}. */
    EXCLUSIVE_MAXIMUM,
    /** See {@code exclusiveMinimum}. */
    EXCLUSIVE_MINIMUM,
    /** The value is at a place whose schema is {@code false}. */
    FALSE_SCHEMA,
    /** See {@code format}. */
    FORMAT,
    /** See {@code maximum}. */
    MAXIMUM,
    /** See {@code maxItems}. */
    MAX_ITEMS,
    /** See {@code maxLength}. */
    MAX_LENGTH,
    /** See {@code maxProperties}. */
    MAX_PROPERTIES,
    /** See {@code minimum}. */
    MINIMUM,
    /** See {@code minItems}. */
    MIN_ITEMS,
    /** See {@code minLength}. */
    MIN_LENGTH,
    /** See {@code minProperties}. */
    MIN_PROPERTIES,
    /** See {@code multipleOf}. */
    MULTIPLE_OF,
    /** The value is a non-JSON value: an undefined value, an error or Java null, or an object with a null name. */
    NON_JSON,
    /** See {@code pattern}. */
    PATTERN,
    /** The pattern could not search the string, for example because it is no well-formed Unicode text. */
    REGEX_FAILURE,
    /** The string is longer than the regex limits allow a pattern to search. */
    REGEX_LIMIT,
    /** The object lacks a field that {@code required} lists. The schema pointer names the listed name. */
    REQUIRED,
    /**
     * The {@code type} keyword does not name the kind of the value, or it names integer and the number has a fractional
     * part.
     */
    TYPE,
    /** No member of the union allows the kind of the value, or no member has the tag value of the object. */
    UNION
}
