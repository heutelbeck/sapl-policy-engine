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
package io.sapl.compiler.expressions;

import static io.sapl.util.SaplTesting.evaluate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Unbound;
import io.sapl.api.model.Value;
import lombok.val;

/**
 * A strict operator whose known operand is of a kind it refuses fails whatever
 * the other operand turns out to be. It decides at once and stays subscribed to
 * the operand that has no value yet.
 */
@DisplayName("Strict operators decide on an operand of a refused kind")
class StrictOperatorEarlyErrorTests {

    private static final Value TEXT    = Value.of("invalid");
    private static final Value NUMBER  = Value.of(1);
    private static final Value BOOLEAN = Value.TRUE;

    static Stream<Arguments> operandsThatDecide() {
        return Stream.of(arguments("<test.a> - <test.b>", "test.a", TEXT, "test.b", NUMBER),
                arguments("<test.a> - <test.b>", "test.b", TEXT, "test.a", NUMBER),
                arguments("<test.a> * <test.b>", "test.a", TEXT, "test.b", NUMBER),
                arguments("<test.a> * <test.b>", "test.b", BOOLEAN, "test.a", NUMBER),
                arguments("<test.a> / <test.b>", "test.a", TEXT, "test.b", NUMBER),
                arguments("<test.a> / <test.b>", "test.b", TEXT, "test.a", NUMBER),
                arguments("<test.a> % <test.b>", "test.a", BOOLEAN, "test.b", NUMBER),
                arguments("<test.a> % <test.b>", "test.b", TEXT, "test.a", NUMBER),
                arguments("<test.a> < <test.b>", "test.a", TEXT, "test.b", NUMBER),
                arguments("<test.a> <= <test.b>", "test.b", TEXT, "test.a", NUMBER),
                arguments("<test.a> > <test.b>", "test.a", BOOLEAN, "test.b", NUMBER),
                arguments("<test.a> >= <test.b>", "test.b", TEXT, "test.a", NUMBER),
                arguments("<test.a> + <test.b>", "test.a", BOOLEAN, "test.b", NUMBER),
                arguments("<test.a> ^ <test.b>", "test.a", TEXT, "test.b", BOOLEAN),
                arguments("<test.a> ^ <test.b>", "test.b", NUMBER, "test.a", BOOLEAN),
                arguments("<test.a> * <test.b> * <test.c>", "test.a", TEXT, "test.b", NUMBER),
                arguments("<test.a> * <test.b> * <test.c>", "test.c", TEXT, "test.b", NUMBER),
                arguments("<test.a> ^ <test.b> ^ <test.c>", "test.a", TEXT, "test.b", BOOLEAN),
                arguments("<test.a> ^ <test.b> ^ <test.c>", "test.c", NUMBER, "test.b", BOOLEAN),
                arguments("\"invalid\" - <test.b>", "test.c", TEXT, "test.b", NUMBER),
                arguments("<test.a> - \"invalid\"", "test.c", TEXT, "test.a", NUMBER));
    }

    @MethodSource("operandsThatDecide")
    @ParameterizedTest(name = "{0} with {1} = {2} decides before {3} has a value")
    @DisplayName("an operand of a refused kind decides the error before the other operand has a value")
    void whenOperandIsOfRefusedKindThenErrorIsDecidedBeforeOtherOperandHasValue(String expression,
            String decidingAttribute, Value decidingValue, String pendingAttribute, Value laterValue) {
        val evaluation = evaluate(expression).with(decidingAttribute, decidingValue);
        val early      = evaluation.result();
        val later      = evaluate(expression)
                .with(Map.of(decidingAttribute, decidingValue, pendingAttribute, laterValue)).result();

        assertThat(early.result()).isInstanceOf(ErrorValue.class).isEqualTo(later.result());
        assertThat(early.attributeDependencies().invocations()).extracting(key -> key.attributeName().full())
                .contains(pendingAttribute);
    }

    static Stream<Arguments> operandsThatDoNotDecide() {
        return Stream.of(arguments("<test.a> + <test.b>", "test.b", BOOLEAN),
                arguments("<test.a> == <test.b>", "test.a", TEXT), arguments("<test.a> != <test.b>", "test.b", TEXT),
                arguments("<test.a> - <test.b>", "test.a", NUMBER),
                arguments("<test.a> ^ <test.b> ^ <test.c>", "test.b", BOOLEAN));
    }

    @MethodSource("operandsThatDoNotDecide")
    @ParameterizedTest(name = "{0} with {1} = {2} waits")
    @DisplayName("an operand that leaves the result open waits for the other operand")
    void whenOperandLeavesResultOpenThenOperatorWaits(String expression, String knownAttribute, Value knownValue) {
        assertThat(evaluate(expression).with(knownAttribute, knownValue).value()).isEqualTo(Unbound.INSTANCE);
    }
}
