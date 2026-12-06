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

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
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

@DisplayName("csv library")
class CsvFunctionLibraryTests {

    private static Value json(String json) {
        return JsonFunctionLibrary.jsonToVal(Value.of(json));
    }

    private static Value written(String json) {
        return CsvFunctionLibrary.valToCsv((ArrayValue) json(json));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("documents")
    @DisplayName("A text with a header line is read as objects with text values")
    void whenDocumentIsValidThenItsRowsAreRead(String rule, String csv, String expectedJson) {
        assertThat(CsvFunctionLibrary.csvToVal(Value.of(csv))).isEqualTo(json(expectedJson));
    }

    static Stream<Arguments> documents() {
        return Stream.of(arguments("a header without records", "a,b", "[]"),
                arguments("records that end with LF", "a,b\n1,2\n3,4\n", """
                        [{"a":"1","b":"2"},{"a":"3","b":"4"}]"""),
                arguments("records that end with CRLF", "a,b\r\n1,2\r\n", """
                        [{"a":"1","b":"2"}]"""), arguments("no line end after the last record", "a,b\n1,2", """
                        [{"a":"1","b":"2"}]"""), arguments("spaces belong to fields and names", "a, b\n 1 , 2 \n", """
                        [{"a":" 1 "," b":" 2 "}]"""),
                arguments("a short record omits the missing names", "a,b\n1\n", """
                        [{"a":"1"}]"""), arguments("empty fields are empty text", "a,b\n,\n", """
                        [{"a":"","b":""}]"""), arguments("empty lines are skipped", "a,b\n\n1,2\n\n3,4\n", """
                        [{"a":"1","b":"2"},{"a":"3","b":"4"}]"""),
                arguments("a byte order mark is removed", "\uFEFFa,b\n1,2\n", """
                        [{"a":"1","b":"2"}]"""), arguments("quoted fields hold commas, quotes and line breaks",
                        "a,b\n\"x, y\",\"q\"\"q\nr\"\n", "[{\"a\":\"x, y\",\"b\":\"q\\\"q\\nr\"}]"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedDocuments")
    @DisplayName("A text outside the contract is an error")
    void whenDocumentIsRejectedThenError(String rule, String csv) {
        assertThat(CsvFunctionLibrary.csvToVal(Value.of(csv))).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> rejectedDocuments() {
        return Stream.of(arguments("empty input", ""), arguments("a duplicate header name", "a,a\n1,2\n"),
                arguments("more fields than the header", "a,b\n1,2,3\n"),
                arguments("a missing closing quote", "a,b\n\"open,2\n"),
                arguments("input beyond the limit", "a\n" + "x".repeat(TextParseLimits.MAX_INPUT_CHARS)));
    }

    @Test
    @DisplayName("Records are written under the names of the first object and end with CRLF")
    void whenRowsAreWrittenThenHeaderAndRecordsEndWithCrLf() {
        assertThat(written("""
                [{"a":"x","b":"y"}]""")).isEqualTo(Value.of("a,b\r\nx,y\r\n"));
    }

    @Test
    @DisplayName("The empty array writes the empty text")
    void whenArrayIsEmptyThenTextIsEmpty() {
        assertThat(written("[]")).isEqualTo(Value.EMPTY_TEXT);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    @DisplayName("Written CSV reads back as the text of its cells")
    void whenRowsAreWrittenThenTheyReadBack(String rule, String json, String expectedJson) {
        assertThat(CsvFunctionLibrary.csvToVal((TextValue) written(json))).isEqualTo(json(expectedJson));
    }

    static Stream<Arguments> rows() {
        return Stream.of(
                arguments("commas, quotes and line breaks survive",
                        "[{\"a\":\"x, y\",\"b\":\"q\\\"q\",\"c\":\"l\\nb\"}]",
                        "[{\"a\":\"x, y\",\"b\":\"q\\\"q\",\"c\":\"l\\nb\"}]"),
                arguments("numbers and booleans become text, null is empty", """
                        [{"a":1.5,"b":true,"c":null}]""", """
                        [{"a":"1.5","b":"true","c":""}]"""), arguments("a missing name writes an empty field", """
                        [{"a":"1","b":"2"},{"b":"3"}]""", """
                        [{"a":"1","b":"2"},{"a":"","b":"3"}]"""),
                arguments("cells that start a formula get an apostrophe", """
                        [{"a":"=1+1","b":"+1","c":"-1","d":"@x","e":"safe"}]""", """
                        [{"a":"'=1+1","b":"'+1","c":"'-1","d":"'@x","e":"safe"}]"""),
                arguments("header names that start a formula get an apostrophe", """
                        [{"=a":"1"}]""", """
                        [{"'=a":"1"}]"""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unwritableRows")
    @DisplayName("Rows CSV cannot hold are an error")
    void whenRowsCannotBeWrittenThenError(String rule, String json) {
        assertThat(written(json)).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> unwritableRows() {
        return Stream.of(arguments("an element that is not an object", """
                [{"a":"1"},7]"""), arguments("a first element that is not an object", "[7]"),
                arguments("a name that is not in the header", """
                        [{"a":"1"},{"a":"2","z":"3"}]"""), arguments("an array as cell", "[{\"a\":[1]}]"),
                arguments("an object as cell", """
                        [{"a":{"k":1}}]"""), arguments("names that collide after escaping", """
                        [{"=a":"1","'=a":"2"}]"""));
    }

    @Test
    @DisplayName("Output beyond the limit is an error")
    void whenOutputExceedsTheLimitThenError() {
        val row = Value.ofObject(Map.of("a", Value.of("a".repeat(TextOutputLimits.MAX_OUTPUT_CHARS))));

        assertThat(CsvFunctionLibrary.valToCsv(ArrayValue.builder().add(row).build())).isInstanceOf(ErrorValue.class);
    }
}
