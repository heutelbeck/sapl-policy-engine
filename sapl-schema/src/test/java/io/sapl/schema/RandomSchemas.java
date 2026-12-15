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

import static java.util.Objects.requireNonNull;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.val;

/**
 * Generates schemas from the keywords of the profile, and values that follow a
 * schema closely enough to be valid about as often as invalid. The same seed
 * gives the same schemas and values. Not every generated schema is in the
 * profile.
 */
final class RandomSchemas {
    private static final int DEFINITIONS               = 3;
    private static final int DEFINITION_DEPTH_LEVELS   = 2;
    private static final int SCHEMA_DEPTH_LEVELS       = 3;
    private static final int VALUE_DEPTH_LEVELS        = 4;
    private static final int LITERAL_DEPTH_LEVELS      = 2;
    private static final int ENUM_LITERAL_DEPTH_LEVELS = 1;
    private static final int LEAF_SCHEMA_CHOICES       = 6;
    private static final int SCHEMA_CHOICES            = 13;
    private static final int LEAF_VALUE_CHOICES        = 4;
    private static final int VALUE_CHOICES             = 6;

    private static final String       TAG_FIELD_NAME        = "k";
    private static final String       ROOT_REFERENCE        = "#";
    private static final String       DEFINITION_REFERENCE  = "#/$defs/";
    private static final String       REPEATING_DEFINITION  = "repeating";
    private static final List<String> FIELD_NAMES           = List.of("a", "b", "c", TAG_FIELD_NAME);
    private static final List<String> STRINGS               = List.of("", "x", "xy", "file", "folder", "\uD83D\uDE00",
            "abc");
    private static final List<String> NUMBERS               = List.of("0", "1", "2", "2.5", "2.50", "-1", "3", "10",
            "0.5", "4", "0.75", "100");
    private static final List<String> DIVISORS              = List.of("1", "2", "0.5", "0.25", "3");
    private static final List<String> TYPE_NAMES            = List.of("string", "number", "integer", "boolean", "null",
            "array", "object");
    private static final List<String> TYPE_NAMES_OF_KINDS   = List.of("string", "number", "boolean", "null", "array",
            "object");
    private static final List<String> UNION_KEYWORDS        = List.of("anyOf", "oneOf");
    private static final List<String> KEYWORDS_FOR_CHILDREN = List.of("type", "properties", "additionalProperties",
            "prefixItems", "items");

    private final Random random;

    RandomSchemas(long seed) {
        random = new Random(seed);
    }

    /** @return a schema with definitions that its references name */
    Value nextSchema() {
        val definitions = new LinkedHashMap<String, Value>();
        for (var index = 0; index < DEFINITIONS; index++) {
            definitions.put("d" + index, schema(DEFINITION_DEPTH_LEVELS));
        }
        var schema = schema(SCHEMA_DEPTH_LEVELS);
        while (!(schema instanceof ObjectValue)) {
            schema = schema(SCHEMA_DEPTH_LEVELS);
        }
        val keywords = new LinkedHashMap<String, Value>((ObjectValue) schema);
        if (chance(25)) {
            nameChildrenTwice(keywords, definitions);
        }
        keywords.put("$defs", Value.ofObject(definitions));
        return Value.ofObject(keywords);
    }

    /** @return a value that follows the schema, with a deviation here and there */
    Value nextValueFor(Value schema) {
        return valueFor(schema, schema, VALUE_DEPTH_LEVELS);
    }

    /**
     * Adds a definition that repeats what the schema says about its fields and
     * elements, and a reference to it. So two schemas name the schema of each
     * field and element.
     */
    private void nameChildrenTwice(Map<String, Value> keywords, Map<String, Value> definitions) {
        if (!keywords.containsKey("type") || keywords.containsKey("$ref")) {
            return;
        }
        val repeated = new LinkedHashMap<String, Value>();
        for (val keyword : KEYWORDS_FOR_CHILDREN) {
            val keywordValue = keywords.get(keyword);
            if (keywordValue != null) {
                repeated.put(keyword, keywordValue);
            }
        }
        definitions.put(REPEATING_DEFINITION, Value.ofObject(repeated));
        keywords.put("$ref", Value.of(DEFINITION_REFERENCE + REPEATING_DEFINITION));
    }

    private boolean chance(int percent) {
        return random.nextInt(100) < percent;
    }

    private <T> T oneOf(List<T> choices) {
        return choices.get(random.nextInt(choices.size()));
    }

    private <T> T removeOneOf(List<T> choices) {
        return choices.remove(random.nextInt(choices.size()));
    }

    private Value number() {
        return Value.of(new BigDecimal(oneOf(NUMBERS)));
    }

    private Value schema(int depth) {
        return switch (random.nextInt(depth <= 0 ? LEAF_SCHEMA_CHOICES : SCHEMA_CHOICES)) {
        case 0     -> ofType("string", depth);
        case 1     -> ofType(chance(50) ? "number" : "integer", depth);
        case 2     -> ofType("boolean", depth);
        case 3     -> ofType("null", depth);
        case 4     -> literal();
        case 5     -> chance(30) ? Value.of(chance(70)) : Value.EMPTY_OBJECT;
        case 6, 7  -> ofType("object", depth);
        case 8     -> ofType("array", depth);
        case 9, 10 -> union(depth);
        case 11    -> reference();
        default    -> ofTypeArray(depth);
        };
    }

    private Value ofType(String typeName, int depth) {
        return Value.ofObject(keywordsOfType(typeName, depth));
    }

    private Map<String, Value> keywordsOfType(String typeName, int depth) {
        val keywords = new LinkedHashMap<String, Value>();
        keywords.put("type", Value.of(typeName));
        addKeywordsFor(typeName, keywords, depth);
        if (depth > 0 && chance(15)) {
            keywords.put("allOf", Value.ofArray(schemasOfAllOf(typeName, depth)));
        }
        return keywords;
    }

    /** Schemas of the same type, so that a value can satisfy them together with the schema that names them. */
    private List<Value> schemasOfAllOf(String typeName, int depth) {
        val schemas = new ArrayList<Value>();
        for (var count = 1 + random.nextInt(2); count > 0; count--) {
            schemas.add(chance(25) ? referenceOfType(typeName, depth) : ofType(typeName, depth - 1));
        }
        return schemas;
    }

    private void addKeywordsFor(String typeName, Map<String, Value> keywords, int depth) {
        switch (typeName) {
        case "string"            -> addStringKeywords(keywords);
        case "number", "integer" -> addNumberKeywords(keywords);
        case "object"            -> addObjectKeywords(keywords, depth);
        case "array"             -> addArrayKeywords(keywords, depth);
        default                  -> {
            // Booleans and null have no keywords of their own.
        }
        }
    }

    private void addStringKeywords(Map<String, Value> keywords) {
        if (chance(30)) {
            keywords.put("minLength", Value.of(random.nextInt(3)));
        }
        if (chance(30)) {
            keywords.put("maxLength", Value.of(random.nextInt(4)));
        }
    }

    private void addNumberKeywords(Map<String, Value> keywords) {
        if (chance(25)) {
            keywords.put("minimum", number());
        }
        if (chance(25)) {
            keywords.put("maximum", number());
        }
        if (chance(15)) {
            keywords.put("exclusiveMinimum", number());
        }
        if (chance(15)) {
            keywords.put("exclusiveMaximum", number());
        }
        if (chance(20)) {
            keywords.put("multipleOf", Value.of(new BigDecimal(oneOf(DIVISORS))));
        }
    }

    private void addObjectKeywords(Map<String, Value> keywords, int depth) {
        if (chance(85)) {
            val properties = new LinkedHashMap<String, Value>();
            for (val name : FIELD_NAMES) {
                if (chance(45)) {
                    properties.put(name, schema(depth - 1));
                }
            }
            keywords.put("properties", Value.ofObject(properties));
        }
        if (chance(50)) {
            keywords.put("required",
                    Value.ofArray(FIELD_NAMES.stream().filter(name -> chance(35)).<Value>map(Value::of).toList()));
        }
        if (chance(40)) {
            keywords.put("additionalProperties", chance(50) ? Value.FALSE : schema(depth - 1));
        }
        if (chance(15)) {
            keywords.put("minProperties", Value.of(random.nextInt(3)));
        }
        if (chance(15)) {
            keywords.put("maxProperties", Value.of(random.nextInt(4)));
        }
    }

    private void addArrayKeywords(Map<String, Value> keywords, int depth) {
        if (chance(35)) {
            val prefixItems = new ArrayList<Value>();
            for (var count = 1 + random.nextInt(2); count > 0; count--) {
                prefixItems.add(schema(depth - 1));
            }
            keywords.put("prefixItems", Value.ofArray(prefixItems));
        }
        if (chance(60)) {
            keywords.put("items", chance(15) ? Value.FALSE : schema(depth - 1));
        }
        if (chance(15)) {
            keywords.put("minItems", Value.of(random.nextInt(3)));
        }
        if (chance(15)) {
            keywords.put("maxItems", Value.of(random.nextInt(4)));
        }
    }

    private Value literal() {
        if (chance(40)) {
            return Value.ofObject(Map.of("const", anyValue(LITERAL_DEPTH_LEVELS)));
        }
        val literals = new ArrayList<Value>();
        for (var count = random.nextInt(4); count > 0; count--) {
            literals.add(anyValue(ENUM_LITERAL_DEPTH_LEVELS));
        }
        return Value.ofObject(Map.of("enum", Value.ofArray(literals)));
    }

    private Value union(int depth) {
        val members  = chance(30) ? objectsWithTagValues(depth) : membersOfDisjointKinds(depth);
        val keywords = new LinkedHashMap<String, Value>();
        keywords.put(oneOf(UNION_KEYWORDS), Value.ofArray(members));
        if (chance(20)) {
            keywords.put("type", Value.of("object"));
            addObjectKeywords(keywords, depth - 1);
        }
        return Value.ofObject(keywords);
    }

    private List<Value> objectsWithTagValues(int depth) {
        val tagValues = new ArrayList<Value>(List.of(Value.of("file"), Value.of("folder"), Value.ONE,
                Value.of(new BigDecimal("2.5")), Value.ofArray(List.of(Value.ONE)),
                Value.ofObject(Map.of("a", Value.ONE)), Value.of(new BigDecimal("2.50"))));
        val members   = new ArrayList<Value>();
        for (var count = 2 + random.nextInt(2); count > 0; count--) {
            val member     = keywordsOfType("object", depth - 1);
            val properties = new LinkedHashMap<String, Value>();
            if (member.get("properties") instanceof ObjectValue present) {
                properties.putAll(present);
            }
            properties.put(TAG_FIELD_NAME, Value.ofObject(Map.of("const", removeOneOf(tagValues))));
            member.put("properties", Value.ofObject(properties));
            val required = new ArrayList<Value>();
            if (member.get("required") instanceof ArrayValue present) {
                required.addAll(present);
            }
            if (!required.contains(Value.of(TAG_FIELD_NAME))) {
                required.add(Value.of(TAG_FIELD_NAME));
            }
            member.put("required", Value.ofArray(required));
            members.add(Value.ofObject(member));
        }
        if (chance(40)) {
            members.add(ofType("string", depth - 1));
        }
        return members;
    }

    private List<Value> membersOfDisjointKinds(int depth) {
        val typeNames = new ArrayList<>(TYPE_NAMES_OF_KINDS);
        val members   = new ArrayList<Value>();
        for (var count = 2 + random.nextInt(2); count > 0; count--) {
            val typeName = removeOneOf(typeNames);
            members.add(chance(15) ? referenceOfType(typeName, depth) : ofType(typeName, depth - 1));
        }
        return members;
    }

    private String referenceText() {
        if (chance(10)) {
            return ROOT_REFERENCE;
        }
        return DEFINITION_REFERENCE + "d" + random.nextInt(DEFINITIONS);
    }

    private Value reference() {
        val keywords = new LinkedHashMap<String, Value>();
        keywords.put("$ref", Value.of(referenceText()));
        if (chance(30)) {
            val typeName = oneOf(TYPE_NAMES);
            keywords.put("type", Value.of(typeName));
            addKeywordsFor(typeName, keywords, 1);
        }
        if (chance(10)) {
            keywords.put("description", Value.of("text"));
        }
        return Value.ofObject(keywords);
    }

    private Value referenceOfType(String typeName, int depth) {
        val keywords = keywordsOfType(typeName, depth - 1);
        keywords.put("$ref", Value.of(referenceText()));
        return Value.ofObject(keywords);
    }

    private Value ofTypeArray(int depth) {
        val typeNames   = new ArrayList<>(TYPE_NAMES_OF_KINDS);
        val namedTypes  = new ArrayList<Value>();
        val constraints = new LinkedHashMap<String, Value>();
        for (var count = 1 + random.nextInt(3); count > 0; count--) {
            val typeName = removeOneOf(typeNames);
            namedTypes.add(Value.of("number".equals(typeName) && chance(40) ? "integer" : typeName));
            addKeywordsFor(typeName, constraints, depth - 1);
        }
        val keywords = new LinkedHashMap<String, Value>();
        keywords.put("type", Value.ofArray(namedTypes));
        keywords.putAll(constraints);
        return Value.ofObject(keywords);
    }

    private Value anyValue(int depth) {
        return switch (random.nextInt(depth <= 0 ? LEAF_VALUE_CHOICES : VALUE_CHOICES)) {
        case 0  -> Value.NULL;
        case 1  -> Value.of(random.nextBoolean());
        case 2  -> number();
        case 3  -> Value.of(oneOf(STRINGS));
        case 4  -> {
            val elements = new ArrayList<Value>();
            for (var count = random.nextInt(4); count > 0; count--) {
                elements.add(anyValue(depth - 1));
            }
            yield Value.ofArray(elements);
        }
        default -> {
            val fields = new TreeMap<String, Value>();
            for (val name : FIELD_NAMES) {
                if (chance(40)) {
                    fields.put(name, anyValue(depth - 1));
                }
            }
            yield Value.ofObject(fields);
        }
        };
    }

    private Value valueFor(Value schema, Value root, int depth) {
        if (depth < 0 || chance(12) || !(schema instanceof ObjectValue keywords)) {
            return anyValue(Math.max(depth, 0));
        }
        if (keywords.containsKey("const") && chance(80)) {
            return keywords.get("const");
        }
        if (keywords.get("enum") instanceof ArrayValue literals && !literals.isEmpty() && chance(80)) {
            return oneOf(literals);
        }
        if (keywords.get("allOf") instanceof ArrayValue schemasOfAllOf && chance(50)) {
            return withOwnFields(valueFor(oneOf(schemasOfAllOf), root, depth - 1), keywords, root, depth);
        }
        for (val unionKeyword : UNION_KEYWORDS) {
            if (keywords.get(unionKeyword) instanceof ArrayValue members
                    && (!keywords.containsKey("properties") || chance(50))) {
                return withOwnFields(valueFor(oneOf(members), root, depth), keywords, root, depth);
            }
        }
        if (keywords.get("$ref") instanceof TextValue(String referenceText)
                && (!keywords.containsKey("type") || chance(60))) {
            return withOwnFields(valueFor(referencedSchema(referenceText, root), root, depth - 1), keywords, root,
                    depth);
        }
        return valueOfType(keywords, root, depth);
    }

    private static Value referencedSchema(String referenceText, Value root) {
        if (ROOT_REFERENCE.equals(referenceText)) {
            return root;
        }
        val definitions = (ObjectValue) requireNonNull(((ObjectValue) root).get("$defs"));
        return definitions.get(referenceText.substring(DEFINITION_REFERENCE.length()));
    }

    /** An object that follows another schema also gets the fields that the schema itself describes. */
    private Value withOwnFields(Value value, ObjectValue keywords, Value root, int depth) {
        if (!(value instanceof ObjectValue fields) || !keywords.containsKey("properties")) {
            return value;
        }
        val merged = new TreeMap<String, Value>(fields);
        ((ObjectValue) objectFor(keywords, root, depth)).forEach(merged::putIfAbsent);
        return Value.ofObject(merged);
    }

    private Value valueOfType(ObjectValue keywords, Value root, int depth) {
        var type = keywords.get("type");
        if (type instanceof ArrayValue typeNames && !typeNames.isEmpty()) {
            type = oneOf(typeNames);
        }
        if (!(type instanceof TextValue(String typeName))) {
            return anyValue(depth);
        }
        return switch (typeName) {
        case "string"  -> Value.of(oneOf(STRINGS));
        case "number"  -> number();
        case "integer" -> Value.of(random.nextInt(12) - 1);
        case "boolean" -> Value.of(random.nextBoolean());
        case "null"    -> Value.NULL;
        case "array"   -> arrayFor(keywords, root, depth);
        default        -> objectFor(keywords, root, depth);
        };
    }

    private Value arrayFor(ObjectValue keywords, Value root, int depth) {
        val elements = new ArrayList<Value>();
        if (keywords.get("prefixItems") instanceof ArrayValue prefixItems) {
            for (val prefixItem : prefixItems) {
                if (!chance(85)) {
                    break;
                }
                elements.add(valueFor(prefixItem, root, depth - 1));
            }
        }
        val items = keywords.get("items");
        if (!Value.FALSE.equals(items) || chance(10)) {
            for (var count = random.nextInt(3); count > 0; count--) {
                elements.add(valueFor(items, root, depth - 1));
            }
        }
        return Value.ofArray(elements);
    }

    private Value objectFor(ObjectValue keywords, Value root, int depth) {
        val fields     = new TreeMap<String, Value>();
        val properties = keywords.get("properties") instanceof ObjectValue present ? present : Value.EMPTY_OBJECT;
        val required   = keywords.get("required") instanceof ArrayValue present ? present : Value.EMPTY_ARRAY;
        for (val name : FIELD_NAMES) {
            val isRequired = required.contains(Value.of(name));
            if (properties.containsKey(name) && chance(isRequired ? 95 : 55)) {
                fields.put(name, valueFor(properties.get(name), root, depth - 1));
            } else if (isRequired && chance(90) || chance(8)) {
                fields.put(name, valueFor(keywords.get("additionalProperties"), root, depth - 1));
            }
        }
        return Value.ofObject(fields);
    }
}
