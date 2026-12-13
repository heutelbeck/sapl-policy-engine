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

import io.sapl.api.model.CompiledExpression;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static io.sapl.util.SaplTesting.compilationContext;
import static io.sapl.util.SaplTesting.compileExpression;
import static io.sapl.util.SaplTesting.subscriptionContext;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("in-array unrolling")
class InArrayUnrollingCompilerTests {

    private static final String SUBSCRIPTION = """
            {
              "subject": {"n": 2, "role": "admin", "zero": 0, "nums": [1, 2], "obj": {"a": 1}},
              "action": "read",
              "resource": "document"
            }
            """;

    private static final List<String> NEEDLES = List.of("1", "3", "\"admin\"", "undefined", "null", "(1 / 0)", "[1]",
            "{\"a\": 1}", "1.0", "subject.n", "subject.role", "subject.missing", "(10 / subject.zero)", "subject.nums",
            "subject.obj");

    private static final List<String> HAYSTACKS = List.of("[]", "[1]", "[1, 2]", "[1, 2, 3]", "[2, 1.0, \"admin\"]",
            "[undefined]", "[1, undefined]", "[null]", "[(1 / 0)]", "[1, (1 / 0)]", "[(1 / 0), 1]",
            "[[1], {\"a\": 1}, [1, 2]]", "[1 + 1, \"ad\" + \"min\"]", "[subject.n]", "[1, subject.n]",
            "[1, (10 / subject.zero)]", "[1, 2, 2, 1]", "subject.nums", "\"admin\"", "{\"a\": 2}");

    private static CompiledExpression unrolled(String source) {
        val ctx = compilationContext();
        ctx.setCompilerOptions(
                CompilerOptions.of(Value.ofObject(Map.of(CompilerOptions.OPTION_UNROLL_IN_OPERATOR, Value.TRUE))));
        return compileExpression(source, ctx);
    }

    private static CompiledExpression lookedUp(String source) {
        return compileExpression(source, compilationContext());
    }

    private static Value evaluated(CompiledExpression compiled) {
        if (compiled instanceof Value value) {
            return value;
        }
        return ((PureOperator) compiled).evaluate(subscriptionContext(SUBSCRIPTION));
    }

    private static boolean areOneOperand(CompiledExpression first, CompiledExpression second) {
        return first instanceof PureOperator firstOperator && second instanceof PureOperator secondOperator
                && firstOperator.semanticEquals(secondOperator) && secondOperator.semanticEquals(firstOperator)
                && firstOperator.semanticHash() == secondOperator.semanticHash();
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("in over an array of constants is compiled as the comparisons for equality it stands for")
    void whenHaystackIsArrayOfConstantsThenInIsCompiledAsComparisons(String source, String comparisons) {
        val expected = lookedUp(comparisons);
        assertThat(List.of(areOneOperand(unrolled(source), expected), areOneOperand(lookedUp(source), expected)))
                .containsExactly(true, false);
    }

    private static Stream<Arguments> whenHaystackIsArrayOfConstantsThenInIsCompiledAsComparisons() {
        return Stream.of(arguments("subject.n in [1]", "subject.n == 1"),
                arguments("subject.n in [1, 2]", "subject.n == 1 || subject.n == 2"),
                arguments("subject.role in [\"admin\", \"user\", \"guest\"]",
                        "subject.role == \"admin\" || subject.role == \"user\" || subject.role == \"guest\""),
                arguments("subject.n in [1 + 1, null, [1], {}]",
                        "subject.n == 2 || subject.n == null || subject.n == [1] || subject.n == {}"),
                arguments("(subject.n + 1) in [1, 2]", "(subject.n + 1) == 1 || (subject.n + 1) == 2"),
                arguments("@ in [1, 2]", "@ == 1 || @ == 2"),
                arguments("subject.n in ([1, 2])", "subject.n == 1 || subject.n == 2"),
                arguments("subject.n in [1, undefined, 2]", "subject.n == 1 || subject.n == 2"),
                arguments("subject.n in [undefined, 1]", "subject.n == 1"),
                arguments("[subject.n] any in [1, 2]", "subject.n == 1 || subject.n == 2"),
                arguments("[subject.n] all in [1, 2]", "subject.n == 1 || subject.n == 2"));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("without a defined element the needle is looked up in the empty array, so that its error stays")
    @ValueSource(strings = { "subject.n in []", "subject.n in [undefined]", "subject.n in [undefined, undefined]" })
    void whenHaystackHasNoDefinedElementThenNeedleIsLookedUpInEmptyArray(String source) {
        assertThat(areOneOperand(unrolled(source), lookedUp("subject.n in []"))).isTrue();
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("the compiler option changes how in is compiled, never what it evaluates to")
    void whenInIsUnrolledThenItEvaluatesToWhatLookupEvaluatesTo(String source) {
        assertThat(evaluated(unrolled(source))).isEqualTo(evaluated(lookedUp(source)));
    }

    private static Stream<String> whenInIsUnrolledThenItEvaluatesToWhatLookupEvaluatesTo() {
        return NEEDLES.stream()
                .flatMap(needle -> HAYSTACKS.stream().map(haystack -> "%s in %s".formatted(needle, haystack)));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("the unrolled in looks the needle up among the constants")
    void whenInIsUnrolledThenNeedleIsLookedUpAmongConstants(String source, Value expected) {
        assertThat(evaluated(unrolled(source))).isEqualTo(expected);
    }

    private static Stream<Arguments> whenInIsUnrolledThenNeedleIsLookedUpAmongConstants() {
        return Stream.of(arguments("1 in [1, 2]", Value.TRUE), arguments("3 in [1, 2]", Value.FALSE),
                arguments("1.0 in [1, 2]", Value.TRUE), arguments("[1] in [[1], 2]", Value.TRUE),
                arguments("undefined in [1, 2]", Value.FALSE), arguments("undefined in [undefined]", Value.FALSE),
                arguments("1 in []", Value.FALSE), arguments("undefined in []", Value.FALSE),
                arguments("subject.n in [1, 2]", Value.TRUE), arguments("subject.n in [1, 3]", Value.FALSE),
                arguments("subject.role in [\"user\", \"admin\"]", Value.TRUE),
                arguments("subject.missing in [1, 2]", Value.FALSE),
                arguments("subject.missing in [undefined]", Value.FALSE), arguments("subject.n in []", Value.FALSE));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("an error of the needle or of an element is the result, whatever else is in the array")
    @ValueSource(strings = { "(1 / 0) in [1, 2]", "(1 / 0) in []", "(10 / subject.zero) in [1, 2]",
            "(10 / subject.zero) in []", "1 in [1, (1 / 0)]", "1 in [(1 / 0), 1]", "undefined in [(1 / 0)]",
            "subject.n in [2, (1 / 0)]", "subject.missing in [(1 / 0)]", "[subject.n] any in [2, (1 / 0)]" })
    void whenNeedleOrElementIsErrorThenUnrolledInIsError(String source) {
        assertThat(evaluated(unrolled(source))).isInstanceOf(ErrorValue.class);
    }

    @Test
    @DisplayName("the haystack of a needle that is an error is compiled all the same, so what it must not hold is refused")
    void whenNeedleIsErrorThenTheHaystackIsCompiledAllTheSame() {
        assertThatThrownBy(() -> unrolled("(1 / 0) in [\"a\" =~ \"(\"]")).isInstanceOf(SaplCompilerException.class);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a needle known when compiling is looked up when compiling")
    void whenNeedleAndHaystackAreKnownThenUnrolledInIsKnown(String source, Value expected) {
        assertThat(unrolled(source)).isEqualTo(expected);
    }

    private static Stream<Arguments> whenNeedleAndHaystackAreKnownThenUnrolledInIsKnown() {
        return Stream.of(arguments("1 in [1, 2]", Value.TRUE), arguments("3 in [1, 2]", Value.FALSE),
                arguments("1 in []", Value.FALSE), arguments("undefined in [1]", Value.FALSE),
                arguments("undefined in []", Value.FALSE));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("in is looked up as a whole for an element that is an error or known only at evaluation, for a haystack not written as an array and for a needle that reads an attribute")
    @ValueSource(strings = { "subject.n in [1, (1 / 0)]", "subject.n in [(1 / 0), 2]", "subject.n in [1, subject.zero]",
            "subject.n in [1, (10 / subject.zero)]", "subject.n in [1, <test.attr>]", "subject.n in subject.nums",
            "subject.role in \"administrator\"", "subject.n in {\"a\": 2}", "[subject.n] any in [1, subject.zero]",
            "<test.attr> in [1, 2]", "(subject.n + <test.attr>) in [1, 2]", "<test.attr> in []",
            "[<test.attr>] any in [1, 2]" })
    void whenInIsNoLookupOfNeedleWithoutAttributesInConstantsThenItIsNotUnrolled(String source) {
        assertThat(unrolled(source)).isEqualTo(lookedUp(source));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("the comparisons need what the needle needs and stand where in is written")
    @ValueSource(strings = { "subject.n in [1, 2]", "@ in [1, 2]", "(@ + subject.n) in [1]", "subject.n in []" })
    void whenInIsUnrolledThenItNeedsWhatNeedleNeedsAndStandsWhereItIsWritten(String source) {
        val lookup = (PureOperator) lookedUp(source);
        assertThat(unrolled(source)).isInstanceOfSatisfying(PureOperator.class,
                operator -> assertThat(List.of(operator.isDependingOnSubscription(), operator.isRelativeExpression(),
                        operator.location())).containsExactly(lookup.isDependingOnSubscription(),
                                lookup.isRelativeExpression(), lookup.location()));
    }

}
