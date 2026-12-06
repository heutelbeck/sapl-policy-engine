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
package io.sapl.api.model;

import lombok.val;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("ValueJsonMarshaller Tests")
class ValueJsonMarshallerTests {

    private static final JsonNodeFactory FACTORY         = JsonNodeFactory.instance;
    private static final int             MALICIOUS_DEPTH = ValueJsonMarshaller.MAX_DEPTH + 2;

    private static final String ENTITY_CTHULHU      = "Cthulhu";
    private static final String ENTITY_AZATHOTH     = "Azathoth";
    private static final String ENTITY_NYARLATHOTEP = "Nyarlathotep";
    private static final String LOCATION_RLYEH      = "R'lyeh";
    private static final int    SANITY_THRESHOLD    = 42;
    private static final int    HORROR_LEVEL_MAX    = 100;
    private static final String SURROGATE_PAIR      = "\uD83D\uDE00";

    // Round-trip Conversion Tests: Primitives

    @ParameterizedTest(name = "round-trip null: {0}")
    @MethodSource("nullValues")
    @DisplayName("Round-trip null preserves value")
    void whenRoundTripNullThenPreservesValue(String description, Value value) {
        var node   = ValueJsonMarshaller.toJsonNode(value);
        var result = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(Value.NULL).isInstanceOf(NullValue.class);
    }

    static Stream<Arguments> nullValues() {
        return Stream.of(arguments("singleton", Value.NULL), arguments("new instance", new NullValue()));
    }

    @ParameterizedTest(name = "round-trip boolean: {0}")
    @ValueSource(booleans = { true, false })
    @DisplayName("Round-trip boolean preserves value")
    void whenRoundTripBooleanThenPreservesValue(boolean value) {
        var original = Value.of(value);
        var node     = ValueJsonMarshaller.toJsonNode(original);
        var result   = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(original).isInstanceOf(BooleanValue.class);
        assertThat(node.isBoolean()).isTrue();
        assertThat(node.asBoolean()).isEqualTo(value);
    }

    @ParameterizedTest(name = "round-trip number: {0}")
    @MethodSource("numberValues")
    @DisplayName("Round-trip number preserves value")
    void whenRoundTripNumberThenPreservesValue(BigDecimal value) {
        var original = Value.of(value);
        var node     = ValueJsonMarshaller.toJsonNode(original);
        var result   = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(original).isInstanceOf(NumberValue.class);
        assertThat(node.isNumber()).isTrue();
        assertThat(node.decimalValue()).isEqualByComparingTo(value);
    }

    static Stream<Arguments> numberValues() {
        return Stream.of(arguments(BigDecimal.ZERO), arguments(BigDecimal.ONE), arguments(BigDecimal.TEN),
                arguments(new BigDecimal("-1")), arguments(new BigDecimal("2.5")), arguments(new BigDecimal("42.42")),
                arguments(new BigDecimal("999999999999999999999999999999.999999999999")),
                arguments(new BigDecimal("-0.00000000000000000001")), arguments(new BigDecimal(SANITY_THRESHOLD)),
                arguments(new BigDecimal(HORROR_LEVEL_MAX)));
    }

    @ParameterizedTest(name = "rejected number: {0}")
    @MethodSource
    @DisplayName("a number whose scale magnitude exceeds the bound is rejected as an error, not admitted")
    void whenNumberExceedsBoundThenError(String description, BigDecimal value) {
        var node   = FACTORY.numberNode(value);
        var result = ValueJsonMarshaller.fromJsonNode(node);
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> whenNumberExceedsBoundThenError() {
        return Stream.of(arguments("extreme negative scale", new BigDecimal("1E1000000000")),
                arguments("extreme positive scale", new BigDecimal("1E-1000000000")));
    }

    @ParameterizedTest(name = "non-finite: {0}")
    @MethodSource
    @DisplayName("a non-finite number node (NaN/Infinity) becomes an error instead of throwing on the eval path")
    void whenNonFiniteNumberThenError(String description, double value) {
        var node   = FACTORY.numberNode(value);
        var result = ValueJsonMarshaller.fromJsonNode(node);
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> whenNonFiniteNumberThenError() {
        return Stream.of(arguments("NaN", Double.NaN), arguments("positive infinity", Double.POSITIVE_INFINITY),
                arguments("negative infinity", Double.NEGATIVE_INFINITY));
    }

    @ParameterizedTest(name = "round-trip text: {0}")
    @MethodSource("textValues")
    @DisplayName("Round-trip text preserves value")
    void whenRoundTripTextThenPreservesValue(String description, String value) {
        var original = Value.of(value);
        var node     = ValueJsonMarshaller.toJsonNode(original);
        var result   = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(original).isInstanceOf(TextValue.class);
        assertThat(node.isString()).isTrue();
        assertThat(node.asString()).isEqualTo(value);
    }

    static Stream<Arguments> textValues() {
        return Stream.of(arguments("empty", ""), arguments("space", " "), arguments("simple", "simple"),
                arguments("entity", ENTITY_CTHULHU),
                arguments("incantation", "Ph'nglui mglw'nafh Cthulhu R'lyeh wgah'nagl fhtagn"),
                arguments("unicode", "日本語 中文 한국어 العربية"), arguments("special", "\n\t\r\"'\\"),
                arguments("emoji", "🐙🦑👁️"), arguments("long", "a".repeat(10000)));
    }

    @ParameterizedTest(name = "float {0}")
    @ValueSource(strings = { "0.1", "19.99", "2.5", "1.0E10", "-0.3", "3.4028235E38", "1.4E-45" })
    @DisplayName("a float is the decimal it was written as, not its widening to a double")
    void whenNodeHoldsFloatThenValueIsItsShortestDecimal(String written) {
        val node = JsonNodeFactory.instance.numberNode(Float.parseFloat(written));

        assertThat(ValueJsonMarshaller.fromJsonNode(node)).isEqualTo(Value.of(new BigDecimal(written)));
    }

    @ParameterizedTest(name = "round-trip double: {0}")
    @MethodSource("doubleValues")
    @DisplayName("Round-trip double preserves value")
    void whenRoundTripDoubleThenPreservesValue(String description, double value) {
        var original = Value.of(value);
        var node     = ValueJsonMarshaller.toJsonNode(original);
        var result   = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(original);
    }

    static Stream<Arguments> doubleValues() {
        return Stream.of(arguments("zero", 0.0), arguments("min", Double.MIN_VALUE), arguments("max", Double.MAX_VALUE),
                arguments("e", Math.E), arguments("pi", Math.PI));
    }

    @Test
    @DisplayName("negative zero collapses to the canonical zero value")
    void whenNegativeZeroThenCollapsesToZero() {
        assertThat(Value.of(-0.0)).isEqualTo(Value.of(0.0));
    }

    @Test
    @DisplayName("pretty-printing an error with a null message does not throw")
    void whenPrettyPrintingErrorWithNullMessageThenRendersWithoutThrowing() {
        var errorWithNullMessage = new ErrorValue(new RuntimeException());
        var array                = Value.ofArray(errorWithNullMessage);

        assertThat(ValueJsonMarshaller.toPrettyString(errorWithNullMessage)).contains("ERROR");
        assertThat(ValueJsonMarshaller.toPrettyString(array)).contains("ERROR");
    }

    // Round-trip Conversion Tests: Collections

    @ParameterizedTest(name = "round-trip empty: {0}")
    @MethodSource("emptyCollections")
    @DisplayName("Round-trip empty collection preserves value")
    void whenRoundTripEmptyCollectionThenPreservesValue(String description, Value original, Class<?> expectedType) {
        var node   = ValueJsonMarshaller.toJsonNode(original);
        var result = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(original).isInstanceOf(expectedType);
        assertThat(node).isEmpty();
    }

    static Stream<Arguments> emptyCollections() {
        return Stream.of(arguments("array", Value.EMPTY_ARRAY, ArrayValue.class),
                arguments("object", Value.EMPTY_OBJECT, ObjectValue.class));
    }

    @Test
    @DisplayName("Round-trip simple array preserves value")
    void whenRoundTripSimpleArrayThenPreservesValue() {
        var original = Value.ofArray(Value.of(ENTITY_CTHULHU), Value.of(ENTITY_AZATHOTH),
                Value.of(ENTITY_NYARLATHOTEP));
        var node     = ValueJsonMarshaller.toJsonNode(original);
        var result   = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(original).isInstanceOf(ArrayValue.class);
        assertThat(node.isArray()).isTrue();
        assertThat(node).hasSize(3);
    }

    @Test
    @DisplayName("Round-trip mixed type array preserves value")
    void whenRoundTripMixedTypeArrayThenPreservesValue() {
        var original = Value.ofArray(Value.of(true), Value.of(SANITY_THRESHOLD), Value.of(LOCATION_RLYEH), Value.NULL,
                Value.ofArray(Value.of("nested")));
        var node     = ValueJsonMarshaller.toJsonNode(original);
        var result   = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(original);
        assertThat((ArrayValue) result).hasSize(5);
    }

    @Test
    @DisplayName("Round-trip simple object preserves value")
    void whenRoundTripSimpleObjectThenPreservesValue() {
        var original = Value.ofObject(Map.of("entity", Value.of(ENTITY_CTHULHU), "location", Value.of(LOCATION_RLYEH),
                "sanity", Value.of(SANITY_THRESHOLD), "awakened", Value.of(false)));
        var node     = ValueJsonMarshaller.toJsonNode(original);
        var result   = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(original).isInstanceOf(ObjectValue.class);
        assertThat(node.isObject()).isTrue();
        assertThat(node).hasSize(4);
    }

    @Test
    @DisplayName("Round-trip nested object preserves value")
    void whenRoundTripNestedObjectThenPreservesValue() {
        var original = Value.ofObject(Map.of("cultist",
                Value.ofObject(Map.of("name", Value.of("Abdul Alhazred"), "title", Value.of("Mad Arab"), "sanity",
                        Value.of(0))),
                "tome", Value.ofObject(Map.of("name", Value.of("Necronomicon"), "forbidden", Value.of(true)))));
        var node     = ValueJsonMarshaller.toJsonNode(original);
        var result   = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(original);
    }

    @Test
    @DisplayName("Round-trip complex structure preserves value")
    void whenRoundTripComplexStructureThenPreservesValue() {
        var original = Value.ofObject(Map.of("entities",
                Value.ofArray(
                        Value.ofObject(Map.of("name", Value.of(ENTITY_CTHULHU), "location", Value.of(LOCATION_RLYEH),
                                "power", Value.of(HORROR_LEVEL_MAX))),
                        Value.ofObject(Map.of("name", Value.of(ENTITY_AZATHOTH), "location",
                                Value.of("Court of Azathoth"), "power", Value.of(Integer.MAX_VALUE)))),
                "investigators", Value.ofArray(Value.of("Herbert West"), Value.of("Randolph Carter")), "active",
                Value.of(true)));
        var node     = ValueJsonMarshaller.toJsonNode(original);
        var result   = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(original);
    }

    @Test
    @DisplayName("Round-trip access control policy preserves value")
    void whenRoundTripAccessControlPolicyThenPreservesValue() {
        var original = Value.ofObject(Map.of("subject",
                Value.ofObject(Map.of("userId", Value.of("alice"), "clearanceLevel", Value.of(3), "roles",
                        Value.ofArray(Value.of("analyst"), Value.of("viewer")))),
                "resource", Value.ofObject(Map.of("documentId", Value.of("doc-12345"), "classification",
                        Value.of("confidential"), "department", Value.of("intelligence"))),
                "action", Value.of("read")));
        var node     = ValueJsonMarshaller.toJsonNode(original);
        var result   = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(original);
    }

    // Error Handling Tests

    @Test
    @DisplayName("toJsonNode with null rejects null")
    void whenToJsonNodeWithNullThenRejectsNull() {
        assertThatThrownBy(() -> ValueJsonMarshaller.toJsonNode(null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ValueJsonMarshaller.ERROR_CANNOT_MARSHALL_NULL);
    }

    @Test
    @DisplayName("toJsonNode with undefined rejects undefined")
    void whenToJsonNodeWithUndefinedThenRejectsUndefinedValue() {
        assertThatThrownBy(() -> ValueJsonMarshaller.toJsonNode(Value.UNDEFINED))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ValueJsonMarshaller.ERROR_CANNOT_MARSHALL_UNDEFINED_VALUE);
    }

    @Test
    @DisplayName("toJsonNode with error rejects error")
    void whenToJsonNodeWithErrorThenRejectsErrorValue() {
        var error = Value.error("Eldritch horror encountered");

        assertThatThrownBy(() -> ValueJsonMarshaller.toJsonNode(error)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ValueJsonMarshaller.ERROR_CANNOT_MARSHALL_ERROR_VALUE.formatted(error.message()));
    }

    @Test
    @DisplayName("toJsonNode with nested undefined rejects")
    void whenToJsonNodeWithNestedUndefinedThenRejectsNestedUndefined() {
        var arrayWithUndefined = Value.ofArray(Value.of(ENTITY_CTHULHU), Value.UNDEFINED);

        assertThatThrownBy(() -> ValueJsonMarshaller.toJsonNode(arrayWithUndefined))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ValueJsonMarshaller.ERROR_CANNOT_MARSHALL_UNDEFINED_VALUE);
    }

    @Test
    @DisplayName("toJsonNode with nested error rejects")
    void whenToJsonNodeWithNestedErrorThenRejectsNestedError() {
        var objectWithError = Value
                .ofObject(Map.of("entity", Value.of(ENTITY_CTHULHU), "status", Value.error("Gone mad")));

        assertThatThrownBy(() -> ValueJsonMarshaller.toJsonNode(objectWithError))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest(name = "fromJsonNode handles: {0}")
    @MethodSource("specialJsonNodes")
    @DisplayName("fromJsonNode handles special nodes correctly")
    void whenFromJsonNodeWithSpecialNodesThenHandlesCorrectly(String description, JsonNode node, Value expected) {
        var result = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(expected);
    }

    static Stream<Arguments> specialJsonNodes() {
        var objectNode = FACTORY.objectNode();
        return Stream.of(arguments("null", null, Value.NULL), arguments("null node", FACTORY.nullNode(), Value.NULL),
                arguments("missing node", objectNode.get("nonexistent"), Value.NULL));
    }

    @ParameterizedTest(name = "fromJsonNode returns error for: {0}")
    @MethodSource("unsupportedJsonNodes")
    @DisplayName("fromJsonNode returns error for unsupported types")
    void whenFromJsonNodeWithUnsupportedTypeThenReturnsError(String description, JsonNode node) {
        var result = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result)
                .isEqualTo(Value.error(ValueJsonMarshaller.ERROR_UNKNOWN_JSON_NODE_TYPE.formatted(node.getNodeType())));
    }

    static Stream<Arguments> unsupportedJsonNodes() {
        return Stream.of(arguments("binary", FACTORY.binaryNode(new byte[] { 0x01, 0x02, 0x03 })),
                arguments("pojo", FACTORY.pojoNode(new Object())));
    }

    // JSON Compatibility Tests

    @ParameterizedTest(name = "isJsonCompatible true for: {0}")
    @MethodSource("jsonCompatibleValues")
    @DisplayName("isJsonCompatible returns true for compatible values")
    void whenIsJsonCompatibleWithCompatibleValueThenReturnsTrue(String description, Value value) {
        assertThat(ValueJsonMarshaller.isJsonCompatible(value)).isTrue();
    }

    static Stream<Arguments> jsonCompatibleValues() {
        return Stream.of(arguments("null", Value.NULL), arguments("true", Value.TRUE), arguments("false", Value.FALSE),
                arguments("number", Value.of(SANITY_THRESHOLD)), arguments("text", Value.of(ENTITY_CTHULHU)),
                arguments("empty array", Value.EMPTY_ARRAY), arguments("empty object", Value.EMPTY_OBJECT),
                arguments("simple array", Value.ofArray(Value.of("item1"), Value.of("item2"))),
                arguments("simple object", Value.ofObject(Map.of("key", Value.of("value")))),
                arguments("nested structure",
                        Value.ofObject(Map.of("investigators", Value.ofArray(Value.of("Carter"), Value.of("West")),
                                "active", Value.of(true)))),
                arguments("max depth", createDeeplyNestedArray(ValueJsonMarshaller.MAX_DEPTH)));
    }

    @ParameterizedTest(name = "isJsonCompatible false for: {0}")
    @MethodSource("jsonIncompatibleValues")
    @DisplayName("isJsonCompatible returns false for incompatible values")
    void whenIsJsonCompatibleWithIncompatibleValueThenReturnsFalse(String description, Value value) {
        assertThat(ValueJsonMarshaller.isJsonCompatible(value)).isFalse();
    }

    static Stream<Arguments> jsonIncompatibleValues() {
        return Stream.of(arguments("undefined", Value.UNDEFINED), arguments("error", Value.error("Eldritch horror")),
                arguments("nested undefined in array", Value.ofArray(Value.of(ENTITY_CTHULHU), Value.UNDEFINED)),
                arguments("nested error in object", Value.ofObject(Map.of("status", Value.error("Madness")))),
                arguments("deeply nested error",
                        Value.ofObject(Map.of("outer",
                                Value.ofArray(Value.ofObject(Map.of("inner", Value.error("Deep horror"))))))),
                arguments("excessive depth", createDeeplyNestedArray(MALICIOUS_DEPTH)));
    }

    @Test
    @DisplayName("isJsonCompatible with null returns false")
    void whenIsJsonCompatibleWithNullThenReturnsFalse() {
        assertThat(ValueJsonMarshaller.isJsonCompatible(null)).isFalse();
    }

    @Test
    @DisplayName("isJsonCompatible with incompatible value does not throw")
    void whenIsJsonCompatibleWithIncompatibleThenDoesNotThrow() {
        assertThatCode(() -> ValueJsonMarshaller.isJsonCompatible(Value.UNDEFINED)).doesNotThrowAnyException();
        assertThatCode(() -> ValueJsonMarshaller.isJsonCompatible(Value.error("test"))).doesNotThrowAnyException();
        assertThatCode(() -> ValueJsonMarshaller.isJsonCompatible(null)).doesNotThrowAnyException();
    }

    // Depth Protection Tests

    @ParameterizedTest(name = "toJsonNode rejects excessive depth: {0}")
    @MethodSource("excessivelyDeepValueStructures")
    @DisplayName("toJsonNode rejects excessive depth")
    void whenToJsonNodeWithExcessiveDepthThenRejects(String description, Value deepStructure) {
        assertThatThrownBy(() -> ValueJsonMarshaller.toJsonNode(deepStructure))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ValueJsonMarshaller.ERROR_MAXIMUM_NESTING_DEPTH_EXCEEDED);
    }

    static Stream<Arguments> excessivelyDeepValueStructures() {
        return Stream.of(arguments("arrays", createDeeplyNestedArray(MALICIOUS_DEPTH)),
                arguments("objects", createDeeplyNestedObject()), arguments("mixed", createDeeplyNestedMixed()),
                arguments("auth context", createMaliciousAuthorizationContext()));
    }

    @Test
    @DisplayName("toJsonNode with max depth accepts")
    void whenToJsonNodeWithMaxDepthThenAccepts() {
        var deepArray = createDeeplyNestedArray(ValueJsonMarshaller.MAX_DEPTH);

        assertThatCode(() -> ValueJsonMarshaller.toJsonNode(deepArray)).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "fromJsonNode rejects excessive depth: {0}")
    @MethodSource("excessivelyDeepJsonNodes")
    @DisplayName("fromJsonNode returns error for excessive depth")
    void whenFromJsonNodeWithExcessiveDepthThenReturnsError(String description, JsonNode deepNode) {
        var result = ValueJsonMarshaller.fromJsonNode(deepNode);

        assertThat(result).isEqualTo(Value.error(ValueJsonMarshaller.ERROR_MAXIMUM_NESTING_DEPTH_EXCEEDED));
    }

    static Stream<Arguments> excessivelyDeepJsonNodes() {
        return Stream.of(arguments("arrays", createDeeplyNestedJsonArray(MALICIOUS_DEPTH)),
                arguments("objects", createDeeplyNestedJsonObject()));
    }

    @Test
    @DisplayName("fromJsonNode with max depth accepts")
    void whenFromJsonNodeWithMaxDepthThenAccepts() {
        var deepNode = createDeeplyNestedJsonArray(ValueJsonMarshaller.MAX_DEPTH);
        var result   = ValueJsonMarshaller.fromJsonNode(deepNode);

        assertThat(result).isNotInstanceOf(ErrorValue.class);
    }

    // ofJson Tests

    @ParameterizedTest(name = "ofJson parses: {0}")
    @MethodSource("validJsonStrings")
    @DisplayName("json() parses valid JSON strings")
    void whenValidJson_thenJsonReturnsExpectedValue(String description, String json, Value expected) {
        var result = ValueJsonMarshaller.json(json);

        assertThat(result).isEqualTo(expected);
    }

    static Stream<Arguments> validJsonStrings() {
        return Stream.of(arguments("null", "null", Value.NULL), arguments("true", "true", Value.TRUE),
                arguments("false", "false", Value.FALSE), arguments("integer", "42", Value.of(42)),
                arguments("negative", "-17", Value.of(-17)),
                arguments("decimal", "2.5", Value.of(new BigDecimal("2.5"))),
                arguments("empty string", "\"\"", Value.EMPTY_TEXT),
                arguments("simple string", "\"Cthulhu\"", Value.of(ENTITY_CTHULHU)),
                arguments("empty array", "[]", Value.EMPTY_ARRAY), arguments("empty object", "{}", Value.EMPTY_OBJECT),
                arguments("simple array", "[1, 2, 3]", Value.ofArray(Value.of(1), Value.of(2), Value.of(3))),
                arguments("simple object", "{\"entity\": \"Cthulhu\", \"sanity\": 0}",
                        Value.ofObject(Map.of("entity", Value.of(ENTITY_CTHULHU), "sanity", Value.of(0)))),
                arguments("nested structure", "{\"location\": {\"name\": \"R'lyeh\", \"sunken\": true}}",
                        Value.ofObject(Map.of("location",
                                Value.ofObject(Map.of("name", Value.of(LOCATION_RLYEH), "sunken", Value.TRUE))))),
                arguments("access control subject", "{\"role\": \"admin\", \"clearance\": 5}",
                        Value.ofObject(Map.of("role", Value.of("admin"), "clearance", Value.of(5)))));
    }

    @ParameterizedTest(name = "ofJson returns error for: {0}")
    @MethodSource("invalidJsonStrings")
    @DisplayName("json() returns error for invalid JSON")
    void whenInvalidJson_thenJsonReturnsErrorValue(String description, String json) {
        var result = ValueJsonMarshaller.json(json);

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> invalidJsonStrings() {
        return Stream.of(arguments("unquoted string", "hello"), arguments("trailing comma in array", "[1, 2, 3,]"),
                arguments("trailing comma in object", "{\"key\": \"value\",}"),
                arguments("single quotes", "{'key': 'value'}"), arguments("unclosed brace", "{\"key\": \"value\""),
                arguments("unclosed bracket", "[1, 2, 3"), arguments("unclosed string", "\"unterminated"),
                arguments("invalid escape", "\"bad\\x\""));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "[1, 2", "{\"key\": ", "\"unterminated", "{\"key\": [1, {\"a\": 2}" })
    @DisplayName("JSON text that ends before its value is complete is reported as such, without where the parser stood")
    void whenJsonEndsEarlyThenErrorSaysSo(String json) {
        assertThat(ValueJsonMarshaller.json(json)).isEqualTo(Value.error(ValueJsonMarshaller.ERROR_JSON_ENDS_EARLY));
    }

    @Test
    @DisplayName("json() with empty string returns error")
    void whenJsonWithEmptyStringThenReturnsError() {
        assertThat(ValueJsonMarshaller.json("")).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "exact number: {0}")
    @ValueSource(strings = { "2.50", "12345678901234567890.5", "0.1234567890123456789012345678901234567890",
            "123456789012345678901234567890", "-9223372036854775809", "9223372036854775808.0", "1E-7", "1E1000",
            "1E-1000" })
    @DisplayName("json() and Value.ofJson keep a number exactly as written")
    void whenJsonHoldsNumberThenValueIsExact(String literal) {
        val expected = new BigDecimal(literal);
        val nested   = Value.ofJson("{\"sanity\":[%s]}".formatted(literal));
        val inArray  = nested instanceof ObjectValue object && object.get("sanity") instanceof ArrayValue array
                ? array.getFirst()
                : nested;

        assertThat(Stream.of(ValueJsonMarshaller.json(literal), Value.ofJson(literal), inArray))
                .allSatisfy(value -> assertThat(value).isInstanceOfSatisfying(NumberValue.class,
                        number -> assertThat(number.value()).isEqualTo(expected)));
    }

    @ParameterizedTest(name = "whole number: {0}")
    @ValueSource(strings = { "1E+3", "1.5e2", "100.0", "0.0", "-0E5", "9223372036854775807.00",
            "-9223372036854775808.0", "9223372036854775807E0" })
    @DisplayName("json() and Value.ofJson hold a whole number within 64 bits in one form")
    void whenJsonHoldsWholeNumberWithin64BitsThenValueHasNoScale(String literal) {
        val expected = new BigDecimal(new BigDecimal(literal).toBigIntegerExact());

        assertThat(Stream.of(ValueJsonMarshaller.json(literal), Value.ofJson(literal)))
                .allSatisfy(value -> assertThat(value).isInstanceOfSatisfying(NumberValue.class,
                        number -> assertThat(number.value()).isEqualTo(expected)));
    }

    @ParameterizedTest(name = "number outside the value model: {0}")
    @MethodSource("numbersOutsideValueModel")
    @DisplayName("json() and Value.ofJson refuse the whole document for a number the value model cannot hold")
    void whenJsonHoldsNumberOutsideValueModelThenWholeDocumentIsError(String description, String literal) {
        val nested = "{\"entity\":\"%s\",\"sanity\":[%s]}".formatted(ENTITY_CTHULHU, literal);

        assertThat(Stream.of(ValueJsonMarshaller.json(literal), ValueJsonMarshaller.json(nested), Value.ofJson(nested)))
                .allSatisfy(value -> assertThat(value).isInstanceOf(ErrorValue.class));
    }

    @ParameterizedTest(name = "number outside the value model: {0}")
    @MethodSource("numbersOutsideValueModel")
    @DisplayName("fromJsonNode refuses the whole tree for a number the value model cannot hold")
    void whenTreeHoldsNumberOutsideValueModelThenWholeTreeIsError(String description, String literal) {
        val tree = FACTORY.objectNode();
        tree.put("entity", ENTITY_CTHULHU);
        tree.putArray("sanity").add(new BigDecimal(literal));

        assertThat(ValueJsonMarshaller.fromJsonNode(tree))
                .isEqualTo(Value.error(NumberValueLimits.ERROR_NUMBER_OUT_OF_BOUNDS));
    }

    @ParameterizedTest(name = "inadmissible node: {0}")
    @MethodSource
    @DisplayName("fromJsonNode refuses the whole tree for a node without a value inside it")
    void whenTreeHoldsInadmissibleNodeThenWholeTreeIsError(String description, JsonNode inadmissible, Value expected) {
        val inObject = FACTORY.objectNode();
        inObject.put("entity", ENTITY_CTHULHU);
        inObject.set("sanity", inadmissible);
        val inArray = FACTORY.arrayNode().add(ENTITY_AZATHOTH).add(FACTORY.objectNode().set("sanity", inadmissible));

        assertThat(Stream.of(inObject, inArray).map(ValueJsonMarshaller::fromJsonNode))
                .allSatisfy(value -> assertThat(value).isEqualTo(expected));
    }

    static Stream<Arguments> whenTreeHoldsInadmissibleNodeThenWholeTreeIsError() {
        val binary = FACTORY.binaryNode(new byte[] { 0x01 });
        return Stream.of(
                arguments("not a number", FACTORY.numberNode(Double.NaN),
                        Value.error(ValueJsonMarshaller.ERROR_NON_FINITE_NUMBER)),
                arguments("binary", binary,
                        Value.error(ValueJsonMarshaller.ERROR_UNKNOWN_JSON_NODE_TYPE, binary.getNodeType())));
    }

    @ParameterizedTest(name = "unpaired surrogate: {0}")
    @ValueSource(strings = { "\"\\uD83D\"", "[\"\\uDE00 after\"]", "{\"entity\":{\"\\uD83D\":1}}",
            "{\"entity\":[\"before \\uD83D after\"]}" })
    @DisplayName("json() and Value.ofJson refuse the whole document for an unpaired surrogate")
    void whenJsonHoldsUnpairedSurrogateThenWholeDocumentIsError(String json) {
        assertThat(Stream.of(ValueJsonMarshaller.json(json), Value.ofJson(json)))
                .allSatisfy(value -> assertThat(value).isInstanceOf(ErrorValue.class));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "1E99999999999", "0E99999999999", "[1E-99999999999]" })
    @DisplayName("json() returns an error for an exponent beyond 32 bit and does not throw")
    void whenJsonHoldsExponentBeyondIntegerRangeThenError(String json) {
        assertThat(ValueJsonMarshaller.json(json)).isInstanceOf(ErrorValue.class);
    }

    @Test
    @DisplayName("json() reads a document nested as deep as the value model allows")
    void whenJsonIsNestedToTheLimitThenItIsRead() {
        val depth = ValueJsonMarshaller.MAX_DEPTH;
        assertThat(ValueJsonMarshaller.json("[".repeat(depth) + "]".repeat(depth))).isInstanceOf(ArrayValue.class);
    }

    @Test
    @DisplayName("json() keeps a text with a surrogate pair")
    void whenJsonHoldsSurrogatePairThenTextIsKept() {
        assertThat(ValueJsonMarshaller.json("{\"\\uD83D\\uDE00\":\"\\uD83D\\uDE00\"}"))
                .isEqualTo(Value.ofObject(Map.of(SURROGATE_PAIR, Value.of(SURROGATE_PAIR))));
    }

    static Stream<Arguments> numbersOutsideValueModel() {
        val tooManyDigits = NumberValueLimits.MAX_DIGITS + 1;
        return Stream.of(arguments("too many digits", "9".repeat(tooManyDigits)),
                arguments("too many decimal places", "0." + "1".repeat(tooManyDigits)),
                arguments("exponent too large", "1E" + (2 * NumberValueLimits.MAX_SCALE)),
                arguments("exponent too small", "1E-" + (NumberValueLimits.MAX_SCALE + 1)),
                arguments("extreme exponent", "1E-1000000000"));
    }

    // toJsonString Tests

    @ParameterizedTest(name = "toJsonString serializes: {0}")
    @MethodSource("valuesToJsonStrings")
    @DisplayName("toJsonString serializes values correctly")
    void whenValue_thenToJsonStringReturnsExpectedJson(String description, Value value, String expectedJson) {
        var result = ValueJsonMarshaller.toJsonString(value);

        assertThat(result).isEqualTo(expectedJson);
    }

    static Stream<Arguments> valuesToJsonStrings() {
        return Stream.of(arguments("null", Value.NULL, "null"), arguments("true", Value.TRUE, "true"),
                arguments("false", Value.FALSE, "false"), arguments("integer", Value.of(42), "42"),
                arguments("negative", Value.of(-17), "-17"), arguments("text", Value.of(ENTITY_CTHULHU), "\"Cthulhu\""),
                arguments("empty array", Value.EMPTY_ARRAY, "[]"), arguments("empty object", Value.EMPTY_OBJECT, "{}"),
                arguments("simple array", Value.ofArray(Value.of(1), Value.of(2), Value.of(3)), "[1,2,3]"),
                arguments("nested object", Value.ofObject(Map.of("entity", Value.of(ENTITY_CTHULHU))),
                        "{\"entity\":\"Cthulhu\"}"));
    }

    @Test
    @DisplayName("toJsonString with null throws")
    void whenToJsonStringWithNullThenThrows() {
        assertThatThrownBy(() -> ValueJsonMarshaller.toJsonString(null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ValueJsonMarshaller.ERROR_CANNOT_MARSHALL_NULL);
    }

    @Test
    @DisplayName("toJsonString with undefined throws")
    void whenToJsonStringWithUndefinedThenThrows() {
        assertThatThrownBy(() -> ValueJsonMarshaller.toJsonString(Value.UNDEFINED))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ValueJsonMarshaller.ERROR_CANNOT_MARSHALL_UNDEFINED_VALUE);
    }

    @Test
    @DisplayName("toJsonString with error throws")
    void whenToJsonStringWithErrorThenThrows() {
        var error = Value.error("Eldritch horror");

        assertThatThrownBy(() -> ValueJsonMarshaller.toJsonString(error)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ValueJsonMarshaller.ERROR_CANNOT_MARSHALL_ERROR_VALUE.formatted(error.message()));
    }

    // Edge Cases

    @ParameterizedTest(name = "round-trip edge case: {0}")
    @MethodSource("edgeCaseStructures")
    @DisplayName("Round-trip edge cases preserve value")
    void whenRoundTripEdgeCaseThenPreservesValue(String description, Value original) {
        var node   = ValueJsonMarshaller.toJsonNode(original);
        var result = ValueJsonMarshaller.fromJsonNode(node);

        assertThat(result).isEqualTo(original);
    }

    static Stream<Arguments> edgeCaseStructures() {
        // Large structures
        var largeArray = new Value[10000];
        for (int i = 0; i < largeArray.length; i++) {
            largeArray[i] = Value.of("investigator-" + i);
        }

        var largeObjectBuilder = ObjectValue.builder();
        for (int i = 0; i < 10000; i++) {
            largeObjectBuilder.put("cultist-" + i, Value.of("investigator-" + i));
        }

        // Special keys object
        var specialKeysObject = Value
                .ofObject(Map.of("", Value.of("empty key"), " ", Value.of("space key"), "key with spaces",
                        Value.of("spaces in key"), "key-with-dashes", Value.of("dashes"), "key_with_underscores",
                        Value.of("underscores"), "キー", Value.of("unicode key"), "🔑", Value.of("emoji key")));

        return Stream.of(
                // Large structures
                arguments("large array", Value.ofArray(largeArray)),
                arguments("large object", largeObjectBuilder.build()),
                arguments("large string", Value.of("Ph'nglui mglw'nafh Cthulhu R'lyeh wgah'nagl fhtagn ".repeat(1000))),
                arguments("large number", Value.of(new BigDecimal("9".repeat(500) + "." + "9".repeat(500)))),
                // Special keys
                arguments("special keys", specialKeysObject),
                // All null collections
                arguments("all null array", Value.ofArray(Value.NULL, Value.NULL, Value.NULL)),
                arguments("all null object",
                        Value.ofObject(Map.of("entity", Value.NULL, "location", Value.NULL, "status", Value.NULL))));
    }

    // Helper Methods for Creating Deep Structures

    private static Value createDeeplyNestedArray(int depth) {
        Value current = Value.of(SANITY_THRESHOLD);
        for (int i = 0; i < depth - 1; i++) {
            current = Value.ofArray(current);
        }
        return current;
    }

    private static Value createDeeplyNestedObject() {
        Value current = Value.of(SANITY_THRESHOLD);
        for (int i = 0; i < ValueJsonMarshallerTests.MALICIOUS_DEPTH - 1; i++) {
            current = Value.ofObject(Map.of("nest", current));
        }
        return current;
    }

    private static Value createDeeplyNestedMixed() {
        Value current = Value.of(ENTITY_CTHULHU);
        for (int i = 0; i < ValueJsonMarshallerTests.MALICIOUS_DEPTH - 1; i++) {
            if (i % 2 == 0) {
                current = Value.ofArray(current);
            } else {
                current = Value.ofObject(Map.of("data", current));
            }
        }
        return current;
    }

    private static JsonNode createDeeplyNestedJsonArray(int depth) {
        JsonNode current = FACTORY.numberNode(SANITY_THRESHOLD);
        for (int i = 0; i < depth - 1; i++) {
            var array = FACTORY.arrayNode();
            array.add(current);
            current = array;
        }
        return current;
    }

    private static JsonNode createDeeplyNestedJsonObject() {
        JsonNode current = FACTORY.numberNode(SANITY_THRESHOLD);
        for (int i = 0; i < ValueJsonMarshallerTests.MALICIOUS_DEPTH - 1; i++) {
            var object = FACTORY.objectNode();
            object.set("nest", current);
            current = object;
        }
        return current;
    }

    private static Value createMaliciousAuthorizationContext() {
        Value current = Value.ofObject(Map.of("userId", Value.of("attacker"), "malicious", Value.of(true)));
        for (int i = 0; i < ValueJsonMarshallerTests.MALICIOUS_DEPTH; i++) {
            current = Value.ofObject(Map.of("level" + i, current, "metadata", Value.of("layer-" + i)));
        }
        return Value
                .ofObject(Map.of("subject", current, "action", Value.of("exploit"), "resource", Value.of("system")));
    }

    // Pretty Printing Tests

    @ParameterizedTest(name = "toPrettyString primitive: {0}")
    @MethodSource("primitivePrettyStringCases")
    @DisplayName("toPrettyString formats primitives correctly")
    void whenToPrettyStringWithPrimitiveThenFormatsCorrectly(String description, Value value, String expected) {
        assertThat(ValueJsonMarshaller.toPrettyString(value)).isEqualTo(expected);
    }

    static Stream<Arguments> primitivePrettyStringCases() {
        return Stream.of(arguments("null value", Value.NULL, "null"), arguments("true", Value.TRUE, "true"),
                arguments("false", Value.FALSE, "false"), arguments("integer", Value.of(42), "42"),
                arguments("negative", Value.of(-17), "-17"),
                arguments("decimal", Value.of(new BigDecimal("2.5")), "2.5"),
                arguments("simple text", Value.of(ENTITY_CTHULHU), "\"Cthulhu\""),
                arguments("text with quotes", Value.of("He said \"Ph'nglui\""), "\"He said \\\"Ph'nglui\\\"\""),
                arguments("text with newline", Value.of("line1\nline2"), "\"line1\\nline2\""),
                arguments("undefined", Value.UNDEFINED, "undefined"),
                arguments("error", Value.error("Eldritch horror"), "ERROR[message=\"Eldritch horror\"]"),
                arguments("java null", null, "null"));
    }

    @Test
    @DisplayName("toPrettyString with empty collections formats compact")
    void whenToPrettyStringWithEmptyCollectionsThenFormatsCompact() {
        assertThat(ValueJsonMarshaller.toPrettyString(Value.EMPTY_ARRAY)).isNotNull().isEqualTo("[]");
        assertThat(ValueJsonMarshaller.toPrettyString(Value.EMPTY_OBJECT)).isNotNull().isEqualTo("{}");
    }

    @Test
    @DisplayName("toPrettyString with simple array formats on one line")
    void whenToPrettyStringWithSimpleArrayThenFormatsOnOneLine() {
        var array = Value.ofArray(Value.of(1), Value.of(2), Value.of(3));

        assertThat(ValueJsonMarshaller.toPrettyString(array)).isNotNull().isEqualTo("[1, 2, 3]");
    }

    @Test
    @DisplayName("toPrettyString with complex array formats with indentation")
    void whenToPrettyStringWithComplexArrayThenFormatsWithIndentation() {
        var array = Value.ofArray(Value.ofObject(Map.of("entity", Value.of(ENTITY_CTHULHU))),
                Value.ofObject(Map.of("entity", Value.of(ENTITY_AZATHOTH))));

        var result   = ValueJsonMarshaller.toPrettyString(array);
        var expected = """
                [
                  {
                    "entity": "Cthulhu"
                  },
                  {
                    "entity": "Azathoth"
                  }
                ]""";

        assertThat(result).isEqualTo(expected);
    }

    @Test
    @DisplayName("toPrettyString with object formats with indentation")
    void whenToPrettyStringWithObjectThenFormatsWithIndentation() {
        var object = Value.ofObject(Map.of("entity", Value.of(ENTITY_CTHULHU), "location", Value.of(LOCATION_RLYEH),
                "sanity", Value.of(SANITY_THRESHOLD)));

        var result = ValueJsonMarshaller.toPrettyString(object);

        assertThat(result).isNotNull().contains("\"entity\": \"Cthulhu\"").contains("\"location\": \"R'lyeh\"")
                .contains("\"sanity\": 42").startsWith("{\n").endsWith("\n}");
    }

    @Test
    @DisplayName("toPrettyString with nested object formats with proper indentation")
    void whenToPrettyStringWithNestedObjectThenFormatsWithProperIndentation() {
        var nested = Value.ofObject(Map.of("outer", Value.ofObject(Map.of("inner", Value.of("deep horror")))));

        var result   = ValueJsonMarshaller.toPrettyString(nested);
        var expected = """
                {
                  "outer": {
                    "inner": "deep horror"
                  }
                }""";

        assertThat(result).isEqualTo(expected);
    }

    @Test
    @DisplayName("toPrettyString with mixed structure formats correctly")
    void whenToPrettyStringWithMixedStructureThenFormatsCorrectly() {
        var decision = Value.ofObject(Map.of("decision", Value.of("PERMIT"), "obligations",
                Value.ofArray(Value.of("log"), Value.of("notify")), "resource",
                Value.ofObject(Map.of("filtered", Value.TRUE))));

        var result = ValueJsonMarshaller.toPrettyString(decision);

        assertThat(result).isNotNull().contains("\"decision\": \"PERMIT\"")
                .contains("\"obligations\": [\"log\", \"notify\"]")
                .contains("\"resource\": {\n    \"filtered\": true\n  }");
    }

    @Test
    @DisplayName("toPrettyString with error with location includes location")
    void whenToPrettyStringWithErrorWithLocationThenIncludesLocation() {
        var error = new ErrorValue("Access denied", null, new SourceLocation("policy.sapl", null, 5, 20, 10, 10));

        var result = ValueJsonMarshaller.toPrettyString(error);

        assertThat(result).isNotNull().contains("ERROR[").contains("message=\"Access denied\"")
                .contains("at=policy.sapl:10 [5-20]");
    }

    @Test
    @DisplayName("toPrettyString with traced decision produces readable output")
    void whenToPrettyStringWithTracedDecisionThenProducesReadableOutput() {
        var traced = Value.ofObject(Map.of("name", Value.of("permit-all"), "effect", Value.of("PERMIT"), "decision",
                Value.of("PERMIT"), "obligations", Value.EMPTY_ARRAY, "advice", Value.EMPTY_ARRAY, "resource",
                Value.UNDEFINED, "attributes",
                Value.ofArray(Value
                        .ofObject(Map.of("name", Value.of("time.now"), "value", Value.of("2025-01-01T00:00:00Z")))),
                "errors", Value.EMPTY_ARRAY));

        var result = ValueJsonMarshaller.toPrettyString(traced);

        assertThat(result).isNotNull().contains("\"name\": \"permit-all\"").contains("\"decision\": \"PERMIT\"")
                .contains("\"resource\": undefined").contains("\"time.now\"");
    }

    // Lenient Marshalling Tests

    @Test
    @DisplayName("toJsonNodeLenient serializes undefined as typed object")
    void whenUndefinedThenToJsonNodeLenientSerializesAsTypedObject() {
        var result = ValueJsonMarshaller.toJsonNodeLenient(Value.UNDEFINED);

        assertThat(result.isObject()).isTrue();
        assertThat(result).hasSize(1);
        assertThat(result.get("_type").asString()).isEqualTo("undefined");
    }

    @Test
    @DisplayName("toJsonNodeLenient serializes error as typed object with message")
    void whenErrorThenToJsonNodeLenientSerializesAsTypedObjectWithMessage() {
        var error  = Value.error("Something went wrong");
        var result = ValueJsonMarshaller.toJsonNodeLenient(error);

        assertThat(result.isObject()).isTrue();
        assertThat(result.get("_type").asString()).isEqualTo("error");
        assertThat(result.get("message").asString()).isEqualTo("Something went wrong");
    }

    @Test
    @DisplayName("toJsonNodeLenient serializes error with location fields")
    void whenErrorWithLocationThenToJsonNodeLenientIncludesLocationFields() {
        var location = new SourceLocation("policy.sapl", "source code here", 10, 50, 5, 10, 5, 30);
        var error    = new ErrorValue("Parse error", null, location);

        var result = ValueJsonMarshaller.toJsonNodeLenient(error);

        assertThat(result.get("_type").asString()).isEqualTo("error");
        assertThat(result.get("message").asString()).isEqualTo("Parse error");
        assertThat(result.get("documentName").asString()).isEqualTo("policy.sapl");
        assertThat(result.get("line").asInt()).isEqualTo(5);
        assertThat(result.get("column").asInt()).isEqualTo(10);
        assertThat(result.get("endLine").asInt()).isEqualTo(5);
        assertThat(result.get("endColumn").asInt()).isEqualTo(30);
        assertThat(result.has("documentSource")).isFalse();
    }

    @Test
    @DisplayName("toJsonNodeLenient serializes nested undefined in array")
    void whenArrayWithUndefinedThenToJsonNodeLenientSerializesNestedUndefined() {
        var array  = Value.ofArray(Value.of("visible"), Value.UNDEFINED, Value.of(42));
        var result = ValueJsonMarshaller.toJsonNodeLenient(array);

        assertThat(result.isArray()).isTrue();
        assertThat(result.get(0).asString()).isEqualTo("visible");
        assertThat(result.get(1).get("_type").asString()).isEqualTo("undefined");
        assertThat(result.get(2).asInt()).isEqualTo(42);
    }

    @Test
    @DisplayName("toJsonNodeLenient serializes nested error in object")
    void whenObjectWithErrorThenToJsonNodeLenientSerializesNestedError() {
        var object = Value.ofObject(Map.of("status", Value.of("failed"), "error", Value.error("Database timeout")));
        var result = ValueJsonMarshaller.toJsonNodeLenient(object);

        assertThat(result.isObject()).isTrue();
        assertThat(result.get("status").asString()).isEqualTo("failed");
        assertThat(result.get("error").get("_type").asString()).isEqualTo("error");
        assertThat(result.get("error").get("message").asString()).isEqualTo("Database timeout");
    }

    @Test
    @DisplayName("toJsonStringLenient returns valid JSON for error")
    void whenErrorThenToJsonStringLenientReturnsValidJson() {
        var error  = Value.error("Test error");
        var result = ValueJsonMarshaller.toJsonStringLenient(error);

        assertThat(result).contains("\"_type\":\"error\"").contains("\"message\":\"Test error\"");
    }

    @Test
    @DisplayName("toJsonNodeLenient with null throws")
    void whenNullThenToJsonNodeLenientThrows() {
        assertThatThrownBy(() -> ValueJsonMarshaller.toJsonNodeLenient(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ValueJsonMarshaller.ERROR_CANNOT_MARSHALL_NULL);
    }

    @Test
    @DisplayName("toJsonNodeLenient handles regular values unchanged")
    void whenRegularValueThenToJsonNodeLenientBehavesLikeToJsonNode() {
        var value = Value.ofObject(Map.of("name", Value.of(ENTITY_CTHULHU), "sanity", Value.of(0)));

        var lenientResult = ValueJsonMarshaller.toJsonNodeLenient(value);
        var strictResult  = ValueJsonMarshaller.toJsonNode(value);

        assertThat(lenientResult).isEqualTo(strictResult);
    }
}
