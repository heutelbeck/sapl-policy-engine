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
package io.sapl.extensions.attributerepository;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import lombok.val;

import static java.util.stream.Collectors.toCollection;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Text of attribute values and addresses in a database")
class AttributeEncodingTests {

    private static final String PDP_ID = "alpha";

    static Stream<Value> values() {
        return Stream.of(Value.of("u"), Value.of("e"), Value.of("'"), Value.of(""), Value.UNDEFINED, Value.error("u"),
                Value.error(""), Value.NULL, Value.TRUE, Value.of(new BigDecimal("1E+1000")), Value.of(0),
                Value.ofArray(), Value.ofArray(Value.of("u")), Value.ofArray(Value.UNDEFINED),
                Value.ofArray(Value.error("u")), ObjectValue.builder().build(),
                ObjectValue.builder().put("'", Value.UNDEFINED).build(),
                ObjectValue.builder().put("u", Value.of("u")).build(),
                ObjectValue.builder().put("x", Value.ofArray(Value.NULL, Value.of("a\u0000b"))).build(),
                Value.of("a\uD800b"), Value.of("\uDC00"), Value.of("\uD83D\uDE00"),
                ObjectValue.builder().put("\uD800", Value.UNDEFINED).build(),
                ObjectValue.builder().put("~d800", Value.of(1)).put("~", Value.of(2)).build(),
                ObjectValue.builder().put("~".repeat(30_000), Value.of(1)).build(),
                ObjectValue.builder().put("\uD800".repeat(12_000), Value.of(1)).build(),
                new ErrorValue(null, null, null), Value.of("\"\\"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("values")
    @DisplayName("A value read back from its text equals the value")
    void whenValueWrittenThenReadBackEqual(Value value) {
        assertThat(AttributeEncoding.valueFromText(AttributeEncoding.valueText(value))).isEqualTo(new Present(value));
    }

    @Test
    @DisplayName("Different values have different texts")
    void whenValuesDifferThenTextsDiffer() {
        val list  = values().toList();
        val texts = new HashSet<String>();
        list.forEach(value -> texts.add(AttributeEncoding.valueText(value)));
        assertThat(texts).hasSameSizeAs(list);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("values")
    @DisplayName("An address with the value as entity and argument is read back equal")
    void whenAddressWrittenThenReadBackEqual(Value value) {
        val address = new AttributeAddress(value, "test.a", List.of(value, Value.of(1)), PDP_ID);
        assertThat(AttributeEncoding.addressFromText(AttributeEncoding.addressText(address), PDP_ID))
                .isEqualTo(address);
    }

    @Test
    @DisplayName("Different addresses have different texts, an environment attribute and a null entity included")
    void whenAddressesDifferThenTextsDiffer() {
        val addresses = values().map(value -> new AttributeAddress(value, "test.a", List.of(), PDP_ID))
                .collect(toCollection(ArrayList::new));
        addresses.add(new AttributeAddress(null, "test.a", List.of(), PDP_ID));
        val texts = new HashSet<String>();
        addresses.forEach(address -> texts.add(AttributeEncoding.addressText(address)));
        assertThat(texts).hasSameSizeAs(addresses);
    }

    @Test
    @DisplayName("Equal addresses in another notation have the same text")
    void whenAddressesEqualInOtherNotationThenSameText() {
        val written = new AttributeAddress(Value.ofJson("""
                {"a": 1, "b": [1.0, "x"]}"""), "test.a", List.of(Value.ofJson("1.50")), PDP_ID);
        val read    = new AttributeAddress(Value.ofJson("""
                {"b": [1, "x"], "a": 1.00}"""), "test.a", List.of(Value.ofJson("1.5")), PDP_ID);
        assertThat(AttributeEncoding.addressText(written)).isEqualTo(AttributeEncoding.addressText(read));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "", "x", "v", "v{", "t", "t\"x\"", "t\"uu\"", "t[\"u\"", "t1 2", "v1e2000", "t1e2000",
            "v{\"~0061\":1}", "v{\"~D800\":1}", "v{\"~zzzz\":1}", "v{\"~d8\":1}", "v{\"a\":1,\"a\":2}",
            "t{\"a\":1,\"a\":2}", "v{\"~\uFF44800\":1}", "v{\"~d83d~de00\":1}" })
    @DisplayName("A text not written as a value is read as unavailable")
    void whenTextMalformedThenUnavailable(String text) {
        assertThat(AttributeEncoding.valueFromText(text)).isInstanceOf(Unavailable.class);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "", "[]", "{}", "{\"name\":1,\"arguments\":[]}", "{\"name\":\"a\"}",
            "{\"name\":\"a\",\"arguments\":[\"x\"]}", "{\"name\":\"a\",\"arguments\":[],\"other\":1}",
            "{\"name\":\"a\",\"arguments\":[]} 1", "{\"name\":\"a\",\"name\":\"b\",\"arguments\":[]}" })
    @DisplayName("A text not written as an address is read as no address")
    void whenAddressTextMalformedThenNull(String text) {
        assertThat(AttributeEncoding.addressFromText(text, PDP_ID)).isNull();
    }
}
