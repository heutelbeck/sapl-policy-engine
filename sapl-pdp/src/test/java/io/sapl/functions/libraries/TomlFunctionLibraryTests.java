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

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("toml library")
class TomlFunctionLibraryTests {

    private static Value json(String json) {
        return JsonFunctionLibrary.jsonToVal(Value.of(json));
    }

    @MethodSource("documents")
    @ParameterizedTest(name = "{0}")
    @DisplayName("A document is read by TOML 1.0")
    void whenDocumentIsValidThenItsValueIsRead(String rule, String toml, String expectedJson) {
        assertThat(TomlFunctionLibrary.tomlToVal(Value.of(toml))).isEqualTo(json(expectedJson));
    }

    static Stream<Arguments> documents() {
        return Stream.of(arguments("the empty document is the empty object", "", "{}"),
                arguments("text, booleans and numbers", "a = \"text\"\nb = 'literal'\nc = true\nd = 1", """
                        {"a":"text","b":"literal","c":true,"d":1}"""),
                arguments("the largest integer", "a = 9223372036854775807", "{\"a\":9223372036854775807}"),
                arguments("integer notations", "a = 1_000\nb = 0x1F\nc = 0o17\nd = 0b11", """
                        {"a":1000,"b":31,"c":15,"d":3}"""),
                arguments("floats keep their digits", "a = 12345678901234567.123\nb = 1e3", """
                        {"a":12345678901234567.123,"b":1E+3}"""),
                arguments("dates and times are text",
                        "a = 1979-05-27T07:32:00Z\nb = 1979-05-27 07:32:00z\nc = 1979-05-27\nd = 07:32:00",
                        """
                                {"a":"1979-05-27T07:32:00Z","b":"1979-05-27T07:32:00Z","c":"1979-05-27","d":"07:32:00"}"""),
                arguments("tables", "[t]\nx = 1\n[t.u]\ny = \"z\"", """
                        {"t":{"x":1,"u":{"y":"z"}}}"""),
                arguments("inline tables and arrays", "a = {b = 1, c = [1, 2]}", """
                        {"a":{"b":1,"c":[1,2]}}"""), arguments("arrays of tables", "[[t]]\nx = 1\n[[t]]\nx = 2", """
                        {"t":[{"x":1},{"x":2}]}"""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedDocuments")
    @DisplayName("A text outside the contract is an error")
    void whenDocumentIsRejectedThenError(String rule, String toml) {
        assertThat(TomlFunctionLibrary.tomlToVal(Value.of(toml))).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> rejectedDocuments() {
        return Stream.of(arguments("malformed", "a = "), arguments("a duplicate key", "a = 1\na = 2"),
                arguments("an integer beyond 64 bit", "a = 9223372036854775808"), arguments("infinity", "a = inf"),
                arguments("negative infinity", "a = -inf"), arguments("not a number", "a = nan"),
                arguments("a float with too many decimal places",
                        "a = 1\n[t]\nb = [1e-" + (NumberValueLimits.MAX_SCALE + 1) + "]"),
                arguments("a float that is too large", "a = 1\nb = 1e" + (2 * NumberValueLimits.MAX_SCALE)),
                arguments("input beyond the limit", "a = '" + "x".repeat(TextParseLimits.MAX_INPUT_CHARS) + "'"));
    }

    @MethodSource("values")
    @ParameterizedTest(name = "{0}")
    @DisplayName("Written TOML reads back to the value it was written from")
    void whenValueIsWrittenThenItReadsBack(String json) {
        val value   = json(json);
        val written = TomlFunctionLibrary.valToToml(value);

        assertThat(TomlFunctionLibrary.tomlToVal((TextValue) written)).isEqualTo(value);
    }

    static Stream<String> values() {
        return Stream.of("""
                {"a":1,"b":"text","c":true,"d":1.5}""", """
                {"t":{"x":1,"u":{"y":"z"}},"l":[1,2],"lo":[{"k":1},{"k":2}],"e":{},"ea":[]}""",
                "{\"a\":9223372036854775807}",
                "{\"key with space\":1,\"q\":\"it's\",\"dq\":\"say \\\"hi\\\"\",\"nl\":\"l1\\nl2\"}");
    }

    @Test
    @DisplayName("The empty object writes the empty text")
    void whenObjectIsEmptyThenTextIsEmpty() {
        assertThat(TomlFunctionLibrary.valToToml(Value.EMPTY_OBJECT)).isEqualTo(Value.EMPTY_TEXT);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unwritableValues")
    @DisplayName("A value TOML cannot hold is an error")
    void whenValueCannotBeWrittenThenError(String rule, String json) {
        assertThat(TomlFunctionLibrary.valToToml(json(json))).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> unwritableValues() {
        return Stream.of(arguments("an array as document", "[1]"), arguments("a text as document", "\"text\""),
                arguments("null", "{\"a\":null}"), arguments("null in an array", "{\"a\":[1,null]}"),
                arguments("an integer beyond 64 bit", "{\"a\":9223372036854775808}"));
    }

    @Test
    @DisplayName("A value with an undefined or error value, or beyond the output limit, cannot be written")
    void whenValueHoldsNoDataOrIsTooLargeThenWritingIsAnError() {
        val oversized = Value.ofObject(Map.of("a", Value.of("a".repeat(TextOutputLimits.MAX_OUTPUT_CHARS))));

        assertThat(Stream.of(Value.UNDEFINED, Value.error("failed"), oversized).map(TomlFunctionLibrary::valToToml))
                .hasOnlyElementsOfType(ErrorValue.class);
    }
}
