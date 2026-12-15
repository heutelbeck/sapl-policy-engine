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

import static io.sapl.schema.SchemaProblem.ANCHOR;
import static io.sapl.schema.SchemaProblem.CONTAINS;
import static io.sapl.schema.SchemaProblem.DEPENDENT_REQUIRED;
import static io.sapl.schema.SchemaProblem.DEPENDENT_SCHEMAS;
import static io.sapl.schema.SchemaProblem.DYNAMIC_ANCHOR;
import static io.sapl.schema.SchemaProblem.DYNAMIC_REF;
import static io.sapl.schema.SchemaProblem.ELSE;
import static io.sapl.schema.SchemaProblem.IF;
import static io.sapl.schema.SchemaProblem.MAX_CONTAINS;
import static io.sapl.schema.SchemaProblem.MIN_CONTAINS;
import static io.sapl.schema.SchemaProblem.MISSING_TYPE;
import static io.sapl.schema.SchemaProblem.NOT;
import static io.sapl.schema.SchemaProblem.PATTERN_PROPERTIES;
import static io.sapl.schema.SchemaProblem.PROPERTY_NAMES;
import static io.sapl.schema.SchemaProblem.THEN;
import static io.sapl.schema.SchemaProblem.UNEVALUATED_ITEMS;
import static io.sapl.schema.SchemaProblem.UNEVALUATED_PROPERTIES;
import static io.sapl.schema.SchemaProblem.UNIQUE_ITEMS;
import static io.sapl.schema.SchemaProblem.UNKNOWN_KEYWORD;
import static io.sapl.schema.SchemaProblem.VOCABULARY;
import static java.util.Map.entry;

import java.util.Map;
import java.util.Set;

import lombok.experimental.UtilityClass;
import lombok.val;

/** The keywords that the vocabulary excludes and the keywords that need a matching type. */
@UtilityClass
class Keywords {
    private static final Map<String, SchemaProblem> EXCLUDED = Map.ofEntries(entry("not", NOT), entry("if", IF),
            entry("then", THEN), entry("else", ELSE), entry("patternProperties", PATTERN_PROPERTIES),
            entry("propertyNames", PROPERTY_NAMES), entry("dependentSchemas", DEPENDENT_SCHEMAS),
            entry("dependentRequired", DEPENDENT_REQUIRED), entry("unevaluatedProperties", UNEVALUATED_PROPERTIES),
            entry("unevaluatedItems", UNEVALUATED_ITEMS), entry("contains", CONTAINS),
            entry("minContains", MIN_CONTAINS), entry("maxContains", MAX_CONTAINS), entry("uniqueItems", UNIQUE_ITEMS),
            entry("$anchor", ANCHOR), entry("$dynamicRef", DYNAMIC_REF), entry("$dynamicAnchor", DYNAMIC_ANCHOR),
            entry("$vocabulary", VOCABULARY));
    // A keyword that constrains values of one kind only.
    private static final Map<String, Kind> KIND_OF_KEYWORD = Map.ofEntries(entry("properties", Kind.OBJECT),
            entry("required", Kind.OBJECT), entry("additionalProperties", Kind.OBJECT),
            entry("minProperties", Kind.OBJECT), entry("maxProperties", Kind.OBJECT), entry("items", Kind.ARRAY),
            entry("prefixItems", Kind.ARRAY), entry("minItems", Kind.ARRAY), entry("maxItems", Kind.ARRAY),
            entry("minLength", Kind.STRING), entry("maxLength", Kind.STRING), entry("pattern", Kind.STRING),
            entry("format", Kind.STRING), entry("minimum", Kind.NUMBER), entry("maximum", Kind.NUMBER),
            entry("exclusiveMinimum", Kind.NUMBER), entry("exclusiveMaximum", Kind.NUMBER),
            entry("multipleOf", Kind.NUMBER));

    /** Rejects a keyword for one kind of value at a node whose type keyword does not name that kind. */
    static void requireMatchingType(String keyword, Set<Kind> declaredKinds, Pointer pointer) {
        val kind = KIND_OF_KEYWORD.get(keyword);
        if (kind != null && !declaredKinds.contains(kind)) {
            throw pointer.problem(MISSING_TYPE);
        }
    }

    /** @return the problem of a keyword that the vocabulary excludes or does not know */
    static InvalidSchemaException outsideVocabulary(String keyword, Pointer pointer) {
        return pointer.problem(EXCLUDED.getOrDefault(keyword, UNKNOWN_KEYWORD));
    }
}
