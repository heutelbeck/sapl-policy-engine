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

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static io.sapl.util.SaplTesting.evaluateExpression;
import static io.sapl.util.SaplTesting.parseExpression;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Chains of negations")
class NegationChainTests {

    @ParameterizedTest(name = "{0} is an error")
    @ValueSource(strings = { "!5", "!!5", "!!!5", "!!!!5", "!!\"text\"", "!!{}", "!![]", "!!null", "!!(5)",
            "!!(1 + 2)" })
    @DisplayName("Any number of negations rejects an operand that is not a boolean")
    void whenOperandIsNotBooleanThenError(String expression) {
        assertThat(evaluateExpression(expression)).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0} is {1}")
    @CsvSource({ "!true, false", "!!true, true", "!!!true, false", "!!!!false, false", "!(1 < 2), false",
            "!!(1 < 2), true", "!!!(1 < 2), false", "!!(1 == 1), true", "!!(true && false), false",
            "!!(true || false), true", "!!(1 in [1]), true" })
    @DisplayName("Negations of a Boolean cancel in pairs")
    void whenOperandIsBooleanThenNegationsCancelInPairs(String expression, boolean expected) {
        assertThat(evaluateExpression(expression)).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0} is an error")
    @DisplayName("An error of the negated expression stays an error")
    @ValueSource(strings = { "!(1 < \"a\")", "!!(1 < \"a\")", "!!(true && 5)" })
    void whenNegatedExpressionFailsThenError(String expression) {
        assertThat(evaluateExpression(expression)).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0} is located at {1}")
    @CsvSource({ "!5, !5", "!!5, !5", "!!!5, !5", "!!!!5, !5", "!!true, true", "!(a < b), a < b", "!!!( a < b ), a < b",
            "!!(a == b), a == b", "!!((a && b)), a && b" })
    @DisplayName("What remains of the negations is located where the failing operation is written")
    void whenNegationsAreFoldedThenTheRemainingNodeKeepsItsLocation(String expression, String expected) {
        val location = parseExpression(expression).location();
        assertThat(expression.substring(location.start(), location.end())).isEqualTo(expected);
    }
}
