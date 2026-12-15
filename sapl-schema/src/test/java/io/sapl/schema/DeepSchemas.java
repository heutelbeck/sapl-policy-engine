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

import static io.sapl.schema.SchemaTestSupport.arrayOf;
import static io.sapl.schema.SchemaTestSupport.json;

import java.util.HashMap;
import java.util.Map;

import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.val;

/** Schemas that are as deep or as long as a hundred thousand levels, and the limits they need. */
@UtilityClass
class DeepSchemas {
    static final int LEVELS = 100_000;

    private static final int SCHEMA_VALUES = 10 * LEVELS;

    static SchemaLimits limits() {
        return new SchemaLimits(LEVELS + 1, LEVELS + 2, SCHEMA_VALUES, 1, SchemaLimits.defaults().regexLimits());
    }

    /** An integer below as many arrays as there are levels, each array the items of the one above. */
    static Value integerBelowArrays() {
        var schema = json("{'type':'integer'}");
        for (var level = 0; level < LEVELS; level++) {
            schema = Value.ofObject(Map.of("type", Value.of("array"), "items", schema));
        }
        return schema;
    }

    /** A reference to a definition that refers to the next one, and so on to a last one that allows a Boolean. */
    static Value chainOfReferences() {
        val definitions = new HashMap<String, Value>();
        for (var index = 0; index < LEVELS; index++) {
            definitions.put("d" + index, Value.ofObject(Map.of("$ref", Value.of("#/$defs/d" + (index + 1)))));
        }
        definitions.put("d" + LEVELS, json("{'type':'boolean'}"));
        return Value.ofObject(Map.of("$defs", Value.ofObject(definitions), "$ref", Value.of("#/$defs/d0")));
    }

    /** A string schema below as many allOf as there are levels, each the only schema of the one above. */
    static Value stringBelowAllOf() {
        var schema = json("{'type':'string'}");
        for (var level = 0; level < LEVELS; level++) {
            schema = Value.ofObject(Map.of("allOf", arrayOf(schema)));
        }
        return schema;
    }

    static String pointerOfInnermostAllOf() {
        return "/allOf/0".repeat(LEVELS);
    }

    static String pointerOfLastDefinition() {
        return "/$defs/d" + LEVELS;
    }

    static Value constant(Value literal) {
        return Value.ofObject(Map.of("const", literal));
    }

    static Value enumeration(Value literal) {
        return Value.ofObject(Map.of("enum", arrayOf(literal)));
    }

    /** A union of two objects that the field k tells apart: one has the literal as its tag value, the other zero. */
    static Value unionWithTagValue(Value literal) {
        val memberWithLiteral = Value.ofObject(Map.of("type", Value.of("object"), "required", arrayOf(Value.of("k")),
                "properties", Value.ofObject(Map.of("k", constant(literal)))));
        val memberWithZero    = json("{'type':'object','required':['k'],'properties':{'k':{'const':0}}}");
        return Value.ofObject(Map.of("oneOf", arrayOf(memberWithLiteral, memberWithZero)));
    }
}
