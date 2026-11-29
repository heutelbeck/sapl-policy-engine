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
import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("yaml library")
class YamlFunctionLibraryTests {

    private static Value json(String json) {
        return JsonFunctionLibrary.jsonToVal(Value.of(json));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("documents")
    @DisplayName("A document is read by the YAML 1.2 Core schema")
    void whenDocumentIsValidThenItsValueIsRead(String rule, String yaml, String expectedJson) {
        assertThat(YamlFunctionLibrary.yamlToVal(Value.of(yaml))).isEqualTo(json(expectedJson));
    }

    static Stream<Arguments> documents() {
        return Stream.of(
                arguments("objects, lists and text", "a: [1, two, {k: v}]", "{\"a\":[1,\"two\",{\"k\":\"v\"}]}"),
                arguments("the explicit empty document is null", "---", "null"),
                arguments("null spellings", "a: null\nb: Null\nc: NULL\nd: ~\ne:",
                        "{\"a\":null,\"b\":null,\"c\":null,\"d\":null,\"e\":null}"),
                arguments("boolean spellings", "a: true\nb: True\nc: TRUE\nd: false\ne: False\nf: FALSE",
                        "{\"a\":true,\"b\":true,\"c\":true,\"d\":false,\"e\":false,\"f\":false}"),
                arguments("decimal, octal and hexadecimal integers", "a: -12\nb: +12\nc: 0o17\nd: 0x1F\ne: 017",
                        "{\"a\":-12,\"b\":12,\"c\":15,\"d\":31,\"e\":17}"),
                arguments("integers of any size", "a: 123456789012345678901234567890",
                        "{\"a\":123456789012345678901234567890}"),
                arguments("decimals keep their digits", "a: 12345678901234567890.123\nb: .5\nc: 1e3",
                        "{\"a\":12345678901234567890.123,\"b\":0.5,\"c\":1E+3}"),
                arguments("decimals at the limits of the value model", "a: 1E-1000\nb: 1E1000",
                        "{\"a\":1E-1000,\"b\":1E+1000}"),
                arguments("other plain scalars and quoted scalars are text",
                        "a: yes\nb: on\nc: 1_000\nd: 2001-12-14\ne: \"12\"\nf: 'true'",
                        "{\"a\":\"yes\",\"b\":\"on\",\"c\":\"1_000\",\"d\":\"2001-12-14\",\"e\":\"12\",\"f\":\"true\"}"),
                arguments("tags choose the kind", "a: !!str 12\nb: !!int \"12\"\nc: !!seq [1]",
                        "{\"a\":\"12\",\"b\":12,\"c\":[1]}"),
                arguments("aliases resolve to scalars and collections", "a: &x 5\nb: *x\nc: &l [1]\nd: *l",
                        "{\"a\":5,\"b\":5,\"c\":[1],\"d\":[1]}"),
                arguments("keys are text as read", "1: one\ntrue: two\n~: three",
                        "{\"1\":\"one\",\"true\":\"two\",\"~\":\"three\"}"),
                arguments("a duplicate key keeps the last value", "a: 1\na: 2", "{\"a\":2}"),
                arguments("the merge key is an ordinary key", "<<: {x: 1}\ny: 2", "{\"<<\":{\"x\":1},\"y\":2}"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedDocuments")
    @DisplayName("A text outside the contract is an error")
    void whenDocumentIsRejectedThenError(String rule, String yaml) {
        assertThat(YamlFunctionLibrary.yamlToVal(Value.of(yaml))).isInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> rejectedDocuments() {
        return Stream.of(arguments("no document", ""), arguments("only a comment", "# nothing"),
                arguments("several documents", "---\na: 1\n---\nb: 2"), arguments("malformed", "a: [1, 2"),
                arguments("infinity", "a: .inf"), arguments("not a number", "a: .nan"),
                arguments("a decimal with too many decimal places",
                        "a: [1, 1E-" + (NumberValueLimits.MAX_SCALE + 1) + "]"),
                arguments("a decimal that is too large", "a: {b: 1E" + (2 * NumberValueLimits.MAX_SCALE) + "}"),
                arguments("a decimal with an exponent beyond 32 bit", "a: 1E99999999999"),
                arguments("a hexadecimal integer with too many digits",
                        "a: 0x" + "f".repeat(NumberValueLimits.MAX_DIGITS - 100)),
                arguments("a tag that does not match the content", "a: !!int abc"),
                arguments("a tag that does not match the node", "a: !!map [1]"),
                arguments("an unknown tag", "a: !custom 1"), arguments("an alias without anchor", "a: *nope"),
                arguments("a recursive alias", "a: &r [*r]"), arguments("a key that is not a scalar", "? [1, 2]\n: 3"),
                arguments("more aliases to collections than allowed",
                        aliasesToOneList(YamlFunctionLibrary.MAX_COLLECTION_ALIASES + 1)),
                arguments("nesting beyond the limit",
                        "[".repeat(YamlFunctionLibrary.MAX_NESTING_DEPTH + 1)
                                + "]".repeat(YamlFunctionLibrary.MAX_NESTING_DEPTH + 1)),
                arguments("input beyond the limit", "a: " + "x".repeat(TextParseLimits.MAX_INPUT_CHARS)));
    }

    private static String aliasesToOneList(int count) {
        return "a: &l [1]\nb: [" + "*l, ".repeat(count) + "]";
    }

    @Test
    @DisplayName("The allowed number of aliases to collections resolves")
    void whenAliasesStayWithinTheLimitThenTheyResolve() {
        val yaml = Value.of(aliasesToOneList(YamlFunctionLibrary.MAX_COLLECTION_ALIASES));

        assertThat(YamlFunctionLibrary.yamlToVal(yaml)).isNotInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest
    @MethodSource("values")
    @DisplayName("Written YAML reads back to the value it was written from")
    void whenValueIsWrittenThenItReadsBack(String json) {
        val value   = json(json);
        val written = YamlFunctionLibrary.valToYaml(value);

        assertThat(YamlFunctionLibrary.yamlToVal((TextValue) written)).isEqualTo(value);
    }

    static Stream<String> values() {
        return Stream.of("null", "42", "\"text\"", "[]", "{}",
                "{\"a\":1,\"b\":\"text\",\"c\":true,\"d\":1.5,\"e\":null}",
                "{\"t\":{\"x\":1,\"u\":{\"y\":\"z\"}},\"l\":[1,2],\"lo\":[{\"k\":1},{\"k\":2}],\"e\":{},\"ea\":[]}",
                "{\"yes\":\"yes\",\"n\":\"no\",\"t\":\"true\",\"num\":\"12\",\"nul\":\"null\",\"tilde\":\"~\",\"hex\":\"0x1F\"}",
                "{\"key with space\":1,\"q\":\"it's\",\"dq\":\"say \\\"hi\\\"\",\"nl\":\"l1\\nl2\",\"colon\":\"a: b\",\"hash\":\"# c\"}",
                "{\"big\":123456789012345678901234567890,\"dec\":12345678901234567890.123}");
    }

    @Test
    @DisplayName("A value with an undefined or error value cannot be written")
    void whenValueHoldsNoDataThenWritingIsAnError() {
        assertThat(Stream.of(Value.UNDEFINED, Value.error("failed"), ArrayValue.builder().add(Value.UNDEFINED).build())
                .map(YamlFunctionLibrary::valToYaml)).hasOnlyElementsOfType(ErrorValue.class);
    }

    @Test
    @DisplayName("Output beyond the limit is an error")
    void whenOutputExceedsTheLimitThenError() {
        val oversized = Value.of("a".repeat(TextOutputLimits.MAX_OUTPUT_CHARS));

        assertThat(YamlFunctionLibrary.valToYaml(oversized)).isInstanceOf(ErrorValue.class);
    }
}
