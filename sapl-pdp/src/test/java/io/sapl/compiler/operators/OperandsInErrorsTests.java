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
package io.sapl.compiler.operators;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.CompiledExpression;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.api.shared.ValueKindNames;
import io.sapl.ast.BinaryOperatorType;
import io.sapl.compiler.expressions.NaryBooleanCompiler;
import io.sapl.compiler.expressions.StratifiedBooleanOperationCompiler;
import lombok.val;

@DisplayName("Operands in the errors of operators")
class OperandsInErrorsTests {

    private static final Value ARRAY  = Value.ofArray(Value.of(1), Value.of(2));
    private static final Value OBJECT = Value.ofObject(Map.of("key", Value.of("text")));

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("The error names the kind of an array or an object and repeats any other operand")
    void whenOperandHasTheWrongKindThenErrorNamesArraysAndObjectsByKind(String description, CompiledExpression result,
            String expectedMessage) {
        assertThat(result).isInstanceOfSatisfying(ErrorValue.class,
                error -> assertThat(error.message()).isEqualTo(expectedMessage));
    }

    static Stream<Arguments> whenOperandHasTheWrongKindThenErrorNamesArraysAndObjectsByKind() {
        val anArray  = ValueKindNames.of(ARRAY);
        val anObject = ValueKindNames.of(OBJECT);
        return Stream.of(
                arguments("1 + array", ArithmeticOperators.add(Value.ONE, ARRAY, null),
                        ArithmeticOperators.ERROR_TYPE_MISMATCH.formatted(anArray)),
                arguments("object < 1", ArithmeticOperators.lessThan(OBJECT, Value.ONE, null),
                        ArithmeticOperators.ERROR_TYPE_MISMATCH.formatted(anObject)),
                arguments("-array", ArithmeticOperators.unaryMinus(ARRAY, null),
                        ArithmeticOperators.ERROR_TYPE_MISMATCH.formatted(anArray)),
                arguments("+object", ArithmeticOperators.unaryPlus(OBJECT, null),
                        ArithmeticOperators.ERROR_TYPE_MISMATCH.formatted(anObject)),
                arguments("1 + text", ArithmeticOperators.add(Value.ONE, Value.of("text"), null),
                        ArithmeticOperators.ERROR_TYPE_MISMATCH.formatted(Value.of("text"))),
                arguments("!array", BooleanOperators.not(ARRAY, null),
                        BooleanOperators.ERROR_TYPE_MISMATCH.formatted(anArray)),
                arguments("!!object", BooleanOperators.checkBoolean(OBJECT, null),
                        BooleanOperators.ERROR_TYPE_MISMATCH.formatted(anObject)),
                arguments("true ^ array", BooleanOperators.xor(Value.TRUE, ARRAY, null),
                        BooleanOperators.ERROR_TYPE_MISMATCH.formatted(anArray)),
                arguments("!5", BooleanOperators.not(Value.of(5), null),
                        BooleanOperators.ERROR_TYPE_MISMATCH.formatted(Value.of(5))),
                arguments("5 && true",
                        StratifiedBooleanOperationCompiler.compile(Value.of(5), Value.TRUE, BinaryOperatorType.LAZY_AND,
                                null),
                        BooleanOperators.ERROR_TYPE_MISMATCH.formatted(Value.of(5))),
                arguments("false || array",
                        StratifiedBooleanOperationCompiler.compile(Value.FALSE, ARRAY, BinaryOperatorType.LAZY_OR,
                                null),
                        BooleanOperators.ERROR_TYPE_MISMATCH.formatted(anArray)),
                arguments("true & object",
                        StratifiedBooleanOperationCompiler.compile(Value.TRUE, OBJECT, BinaryOperatorType.EAGER_AND,
                                null),
                        BooleanOperators.ERROR_TYPE_MISMATCH.formatted(anObject)),
                arguments("text | false",
                        StratifiedBooleanOperationCompiler.compile(Value.of("text"), Value.FALSE,
                                BinaryOperatorType.EAGER_OR, null),
                        BooleanOperators.ERROR_TYPE_MISMATCH.formatted(Value.of("text"))),
                arguments("5 in the place of a Boolean",
                        StratifiedBooleanOperationCompiler.asBoolean(Value.of(5), null),
                        BooleanOperators.ERROR_TYPE_MISMATCH.formatted(Value.of(5))),
                arguments("true && array && true",
                        NaryBooleanCompiler.compile(List.of(Value.TRUE, ARRAY, Value.TRUE), null, Value.FALSE,
                                Value.TRUE),
                        BooleanOperators.ERROR_TYPE_MISMATCH.formatted(anArray)),
                arguments("array in 5", ComparisonOperators.isContainedIn(ARRAY, Value.of(5), null),
                        ComparisonOperators.ERROR_IN_TYPE_MISMATCH.formatted(anArray, Value.of(5))),
                arguments("object in true", ComparisonOperators.isContainedIn(OBJECT, Value.TRUE, null),
                        ComparisonOperators.ERROR_IN_TYPE_MISMATCH.formatted(anObject, Value.TRUE)));
    }

}
