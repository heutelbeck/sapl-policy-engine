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

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import lombok.val;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

import static io.sapl.util.SaplTesting.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Tests for StepCompiler: all step types including KeyStep, IndexStep,
 * WildcardStep, unions, slices, conditions, and recursive descent.
 */
@DisplayName("StepCompiler")
class StepCompilerTests {

    @Nested
    @DisplayName("KeyStep")
    class KeyStepTests {

        @MethodSource
        @ParameterizedTest(name = "{0} = {1}")
        @DisplayName("on Value (compile-time)")
        void onValue(String expr, Value expected) {
            assertCompilesTo(expr, expected);
        }

        static Stream<Arguments> onValue() {
            return Stream.of(arguments("{\"name\": \"alice\"}.name", Value.of("alice")),
                    arguments("{\"user\": {\"name\": \"bob\"}}.user.name", Value.of("bob")),
                    arguments("{\"a\": 1}.b", Value.UNDEFINED), arguments("{}.anyKey", Value.UNDEFINED),
                    arguments("42.foo", Value.UNDEFINED), arguments("\"hello\".length", Value.UNDEFINED),
                    arguments("null.foo", Value.UNDEFINED), arguments("true.foo", Value.UNDEFINED),
                    arguments("{\"key with space\": 123}[\"key with space\"]", Value.of(123)));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("array projection")
        void arrayProjection(String description, String expr, Value expected) {
            val result = compileExpression(expr);
            assertThat(result).isEqualTo(expected);
        }

        static Stream<Arguments> arrayProjection() {
            return Stream.of(
                    arguments("projects over all elements", "[{\"a\": 1}, {\"a\": 2}, {\"a\": 3}].a",
                            array(Value.of(1), Value.of(2), Value.of(3))),
                    arguments("skips elements without key", "[{\"a\": 1}, {\"b\": 2}, {\"a\": 3}].a",
                            array(Value.of(1), Value.of(3))),
                    arguments("skips non-objects", "[{\"a\": 1}, 42, \"str\", {\"a\": 2}].a",
                            array(Value.of(1), Value.of(2))),
                    arguments("empty array returns empty", "[].name", Value.EMPTY_ARRAY),
                    arguments("no matches returns empty", "[{\"x\": 1}, {\"y\": 2}].z", Value.EMPTY_ARRAY));
        }

        @Nested
        @DisplayName("on PureOperator (runtime)")
        class OnPure {

            @Test
            @DisplayName("variable key compiles to pure")
            void variableKeyCompilesToPure() {
                assertCompilesTo("subject.name", PureOperator.class);
            }

            @Test
            @DisplayName("variable key evaluates correctly")
            void variableKeyEvaluatesCorrectly() {
                val subjectData = obj("name", Value.of("alice"), "age", Value.of(30));
                assertPureEvaluatesToWithSubject("subject.name", subjectData, Value.of("alice"));
            }

            @Test
            @DisplayName("chained keys work at runtime")
            void chainedKeysWorkAtRuntime() {
                val subjectData = obj("address", obj("city", Value.of("Berlin")));
                assertPureEvaluatesToWithSubject("subject.address.city", subjectData, Value.of("Berlin"));
            }

            @Test
            @DisplayName("missing key returns undefined")
            void missingKeyReturnsUndefined() {
                val subjectData = obj("name", Value.of("alice"));
                assertPureEvaluatesToWithSubject("subject.missing", subjectData, Value.UNDEFINED);
            }

            @Test
            @DisplayName("preserves is depending on subscription")
            void preservesIsDependingOnSubscription() {
                assertPureDependsOnSubscription("subject.name", true);
            }
        }
    }

    @Nested
    @DisplayName("IndexStep")
    class IndexStepTests {

        @MethodSource
        @ParameterizedTest(name = "{0} = {1}")
        @DisplayName("on Value: valid indices")
        void onValueValid(String expr, Value expected) {
            assertCompilesTo(expr, expected);
        }

        static Stream<Arguments> onValueValid() {
            return Stream.of(arguments("[10, 20, 30][0]", Value.of(10)), arguments("[10, 20, 30][1]", Value.of(20)),
                    arguments("[10, 20, 30][-1]", Value.of(30)), arguments("[10, 20, 30][-2]", Value.of(20)));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}: {1}")
        @DisplayName("an index that selects no element returns an error instead of wrapping to an element")
        void whenIndexSelectsNoElementThenError(String description, String expr) {
            assertThat(compileExpression(expr)).isInstanceOf(ErrorValue.class);
        }

        static Stream<Arguments> whenIndexSelectsNoElementThenError() {
            val outOfBounds = Stream.of("[1, 2, 3][3]", "[1, 2, 3][10]", "[1, 2, 3][-4]", "[1, 2, 3][-10]", "[][0]")
                    .map(expr -> arguments("out of bounds", expr));
            val onNonArray  = Stream.of("{\"a\": 1}[0]", "42[0]", "\"hello\"[0]", "null[0]", "true[0]")
                    .map(expr -> arguments("index on non-array", expr));
            val notAnInt    = Stream
                    .of("[10, 20, 30][(4294967296)]", "[10, 20, 30][(2.5)]", "[10, 20, 30][(4294967297)]")
                    .map(expr -> arguments("dynamic index that is not an exact int", expr));
            return Stream.of(outOfBounds, onNonArray, notAnInt).flatMap(Function.identity());
        }

        @Nested
        @DisplayName("on PureOperator (runtime)")
        class OnPure {

            @Test
            @DisplayName("variable index compiles to pure")
            void variableIndexCompilesToPure() {
                assertCompilesTo("resource[0]", PureOperator.class);
            }

            @Test
            @DisplayName("variable index evaluates correctly")
            void variableIndexEvaluatesCorrectly() {
                val resourceData = array(Value.of("a"), Value.of("b"), Value.of("c"));
                assertPureEvaluatesToWithResource("resource[1]", resourceData, Value.of("b"));
            }

            @Test
            @DisplayName("negative index evaluates correctly")
            void negativeIndexEvaluatesCorrectly() {
                val resourceData = array(Value.of("x"), Value.of("y"), Value.of("z"));
                assertPureEvaluatesToWithResource("resource[-1]", resourceData, Value.of("z"));
            }

            @Test
            @DisplayName("out of bounds returns error")
            void outOfBoundsReturnsError() {
                val resourceData = array(Value.of(1), Value.of(2));
                assertPureEvaluatesToErrorWithResource("resource[5]", resourceData);
            }

            @Test
            @DisplayName("preserves is depending on subscription")
            void preservesIsDependingOnSubscription() {
                assertPureDependsOnSubscription("resource[0]", true);
            }
        }

        @MethodSource
        @DisplayName("chaining")
        @ParameterizedTest(name = "{0} = {1}")
        void chaining(String expr, Value expected) {
            assertCompilesTo(expr, expected);
        }

        static Stream<Arguments> chaining() {
            return Stream.of(arguments("[{\"name\": \"first\"}, {\"name\": \"second\"}][1].name", Value.of("second")),
                    arguments("{\"items\": [10, 20, 30]}.items[2]", Value.of(30)),
                    arguments("[[1, 2], [3, 4], [5, 6]][1][0]", Value.of(3)),
                    arguments("{\"a\": [{\"b\": [1, 2, 3]}]}.a[0].b[-1]", Value.of(3)));
        }
    }

    @Nested
    @DisplayName("WildcardStep")
    class WildcardStepTests {

        @MethodSource
        @DisplayName("on Value")
        @ParameterizedTest(name = "{0}")
        void onValue(String description, String expr, Value expected) {
            val result = compileExpression(expr);
            if (expected instanceof ArrayValue arr && result instanceof ArrayValue resArr) {
                assertThat(resArr).containsExactlyInAnyOrderElementsOf(arr);
            } else {
                assertThat(result).isEqualTo(expected);
            }
        }

        static Stream<Arguments> onValue() {
            return Stream.of(
                    arguments("array.* returns unchanged", "[1, 2, 3].*", array(Value.of(1), Value.of(2), Value.of(3))),
                    arguments("array[*] returns unchanged", "[1, 2, 3][*]",
                            array(Value.of(1), Value.of(2), Value.of(3))),
                    arguments("empty array.* returns empty", "[].*", Value.EMPTY_ARRAY),
                    arguments("object.* returns values", "{\"a\": 1, \"b\": 2}.*", array(Value.of(1), Value.of(2))),
                    arguments("empty object.* returns empty", "{}.*", Value.EMPTY_ARRAY));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("wildcard on non-collection returns errors")
        @ValueSource(strings = { "42.*", "\"hello\".*", "true.*", "null.*" })
        void nonCollectionReturnsError(String expr) {
            val result = compileExpression(expr);
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Nested
        @DisplayName("on PureOperator (runtime)")
        class OnPure {

            @Test
            @DisplayName("variable wildcard compiles to pure")
            void variableWildcardCompilesToPure() {
                assertCompilesTo("resource.*", PureOperator.class);
            }

            @Test
            @DisplayName("array variable evaluates correctly")
            void arrayVariableEvaluatesCorrectly() {
                val resourceData = array(Value.of("x"), Value.of("y"));
                assertPureEvaluatesToWithResource("resource.*", resourceData, resourceData);
            }

            @Test
            @DisplayName("object variable evaluates correctly")
            void objectVariableEvaluatesCorrectly() {
                val resourceData = obj("a", Value.of(1), "b", Value.of(2));
                val result       = evaluateWithResource("resource.*", resourceData);
                assertThat(result).isInstanceOf(ArrayValue.class);
                assertThat((ArrayValue) result).containsExactlyInAnyOrder(Value.of(1), Value.of(2));
            }
        }
    }

    @Nested
    @DisplayName("IndexUnionStep")
    class IndexUnionStepTests {

        @MethodSource
        @DisplayName("on Value")
        @ParameterizedTest(name = "{0}")
        void onValue(String description, String expr, Value expected) {
            assertCompilesTo(expr, expected);
        }

        static Stream<Arguments> onValue() {
            return Stream.of(
                    arguments("selects two indices", "[10, 20, 30, 40][0, 2]", array(Value.of(10), Value.of(30))),
                    arguments("returns in array order", "[10, 20, 30][2, 0]", array(Value.of(10), Value.of(30))),
                    arguments("negative index works", "[10, 20, 30][-1, 0]", array(Value.of(10), Value.of(30))),
                    arguments("deduplicates", "[10, 20, 30][0, 0]", array(Value.of(10))),
                    arguments("ignores out of bounds", "[10, 20, 30][100, 0]", array(Value.of(10))),
                    arguments("all out of bounds returns empty", "[10, 20, 30][100, -100]", Value.EMPTY_ARRAY),
                    arguments("negative out of bounds ignored", "[10, 20, 30][-100, 0]", array(Value.of(10))));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("index union on non-array returns errors")
        @ValueSource(strings = { "{\"a\": 1}[0, 1]", "42[0, 1]", "\"hello\"[0, 1]", "true[0, 1]", "null[0, 1]" })
        void nonArrayReturnsError(String expr) {
            val result = compileExpression(expr);
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Nested
        @DisplayName("on PureOperator (runtime)")
        class OnPure {

            @Test
            @DisplayName("variable index union compiles to pure")
            void variableIndexUnionCompilesToPure() {
                assertCompilesTo("resource[0, 2]", PureOperator.class);
            }

            @Test
            @DisplayName("variable index union evaluates correctly")
            void variableIndexUnionEvaluatesCorrectly() {
                val resourceData = array(Value.of("a"), Value.of("b"), Value.of("c"), Value.of("d"));
                assertPureEvaluatesToWithResource("resource[0, 2]", resourceData, array(Value.of("a"), Value.of("c")));
            }

            @Test
            @DisplayName("out of bounds is ignored")
            void outOfBoundsIsIgnored() {
                val resourceData = array(Value.of(1), Value.of(2));
                assertPureEvaluatesToWithResource("resource[0, 100]", resourceData, array(Value.of(1)));
            }
        }
    }

    @Nested
    @DisplayName("AttributeUnionStep")
    class AttributeUnionStepTests {

        @MethodSource
        @DisplayName("on Value")
        @ParameterizedTest(name = "{0}")
        void onValue(String description, String expr, Value expected) {
            assertCompilesTo(expr, expected);
        }

        static Stream<Arguments> onValue() {
            return Stream.of(
                    arguments("selects two attributes", "{\"a\": 1, \"b\": 2, \"c\": 3}[\"a\", \"b\"]",
                            array(Value.of(1), Value.of(2))),
                    arguments("returns in union order", "{\"a\": 1, \"b\": 2}[\"b\", \"a\"]",
                            array(Value.of(2), Value.of(1))),
                    arguments("deduplicates", "{\"a\": 1, \"b\": 2}[\"a\", \"a\"]", array(Value.of(1))),
                    arguments("ignores missing keys", "{\"a\": 1, \"b\": 2}[\"a\", \"missing\"]", array(Value.of(1))),
                    arguments("all missing returns empty", "{\"a\": 1}[\"x\", \"y\"]", Value.EMPTY_ARRAY));
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "[1, 2, 3][\"a\", \"b\"]", "42[\"a\", \"b\"]", "\"hello\"[\"a\", \"b\"]",
                "true[\"a\", \"b\"]", "null[\"a\", \"b\"]" })
        @DisplayName("attribute union on non-object returns errors")
        void nonObjectReturnsError(String expr) {
            val result = compileExpression(expr);
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Nested
        @DisplayName("on PureOperator (runtime)")
        class OnPure {

            @Test
            @DisplayName("variable attribute union compiles to pure")
            void variableAttributeUnionCompilesToPure() {
                assertCompilesTo("resource[\"a\", \"b\"]", PureOperator.class);
            }

            @Test
            @DisplayName("variable attribute union evaluates correctly")
            void variableAttributeUnionEvaluatesCorrectly() {
                val resourceData = obj("a", Value.of(1), "b", Value.of(2), "c", Value.of(3));
                assertPureEvaluatesToWithResource("resource[\"a\", \"c\"]", resourceData,
                        array(Value.of(1), Value.of(3)));
            }

            @Test
            @DisplayName("missing keys are ignored")
            void missingKeysAreIgnored() {
                val resourceData = obj("a", Value.of(1));
                assertPureEvaluatesToWithResource("resource[\"a\", \"missing\"]", resourceData, array(Value.of(1)));
            }
        }
    }

    @Nested
    @DisplayName("SliceStep")
    class SliceStepTests {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("on Value: valid slices")
        void onValueValid(String description, String expr, Value expected) {
            assertCompilesTo(expr, expected);
        }

        // @formatter:off
        static Stream<Arguments> onValueValid() {
            return Stream.of(
                    // Basic slicing
                    arguments("basic [1:3]", "[10, 20, 30, 40, 50][1:3]",
                            array(Value.of(20), Value.of(30))),
                    arguments("all [:]", "[1, 2, 3][:]",
                            array(Value.of(1), Value.of(2), Value.of(3))),
                    arguments("from index [2:]", "[10, 20, 30, 40, 50][2:]",
                            array(Value.of(30), Value.of(40), Value.of(50))),
                    arguments("to index [:3]", "[10, 20, 30, 40, 50][:3]",
                            array(Value.of(10), Value.of(20), Value.of(30))),
                    // Negative indices
                    arguments("negative from [-3:]", "[10, 20, 30, 40, 50][-3:]",
                            array(Value.of(30), Value.of(40), Value.of(50))),
                    arguments("negative to [:-2]", "[10, 20, 30, 40, 50][:-2]",
                            array(Value.of(10), Value.of(20), Value.of(30))),
                    arguments("negative start positive end [-3:5]", "[10, 20, 30, 40, 50][-3:5]",
                            array(Value.of(30), Value.of(40), Value.of(50))),
                    arguments("positive start negative end [1:-2]", "[10, 20, 30, 40, 50][1:-2]",
                            array(Value.of(20), Value.of(30))),
                    arguments("both negative [-5:-2]", "[10, 20, 30, 40, 50][-5:-2]",
                            array(Value.of(10), Value.of(20), Value.of(30))),
                    // Steps
                    arguments("step 2 [::2]", "[10, 20, 30, 40, 50][::2]",
                            array(Value.of(10), Value.of(30), Value.of(50))),
                    arguments("from to step [1:5:2]", "[10, 20, 30, 40, 50][1:5:2]",
                            array(Value.of(20), Value.of(40))),
                    arguments("reverse [::-1]", "[1, 2, 3][::-1]",
                            array(Value.of(3), Value.of(2), Value.of(1))),
                    arguments("reverse explicit bounds [4:1:-1]", "[10, 20, 30, 40, 50][4:1:-1]",
                            array(Value.of(50), Value.of(40), Value.of(30))),
                    arguments("reverse from index [3::-1]", "[10, 20, 30, 40, 50][3::-1]",
                            array(Value.of(40), Value.of(30), Value.of(20), Value.of(10))),
                    arguments("reverse from last [-1::-1]", "[1, 2, 3][-1::-1]",
                            array(Value.of(3), Value.of(2), Value.of(1))),
                    // Edge cases
                    arguments("from >= to returns empty [3:1]", "[1, 2, 3, 4, 5][3:1]", Value.EMPTY_ARRAY),
                    arguments("start equals end [1:1]", "[1, 2, 3, 4, 5][1:1]", Value.EMPTY_ARRAY),
                    arguments("empty array slice", "[][1:3]", Value.EMPTY_ARRAY),
                    // Out of bounds handling
                    arguments("start beyond length [10:]", "[1, 2, 3][10:]", Value.EMPTY_ARRAY),
                    arguments("end beyond length [:10]", "[1, 2, 3][:10]",
                            array(Value.of(1), Value.of(2), Value.of(3))),
                    arguments("negative start beyond length [-10:]", "[1, 2, 3][-10:]",
                            array(Value.of(1), Value.of(2), Value.of(3))));
        }
        // @formatter:on

        @ParameterizedTest(name = "{0} is {1}")
        @DisplayName("a bound outside the array stands for the end it lies beyond and a large step does not wrap around")
        @CsvSource(delimiter = '|', textBlock = """
                [:-11:-1]                   | [9, 8, 7, 6, 5, 4, 3, 2, 1, 0]
                [:-20:-3]                   | [9, 6, 3, 0]
                [10::-2]                    | [9, 7, 5, 3, 1]
                [20::-3]                    | [9, 6, 3, 0]
                [20:-20:-3]                 | [9, 6, 3, 0]
                [-20::-1]                   | []
                [-11::-2]                   | []
                [5::2147483647]             | [5]
                [-5::2147483647]            | [5]
                [1::2147483646]             | [1]
                [::-2147483648]             | [9]
                [8::-2147483647]            | [8]
                [-2147483648:2147483647]    | [0, 1, 2, 3, 4, 5, 6, 7, 8, 9]
                [2147483647:-2147483648:-1] | [9, 8, 7, 6, 5, 4, 3, 2, 1, 0]
                """)
        void whenABoundIsOutsideTheArrayThenItStandsForTheEndItLiesBeyond(String slice, String expected) {
            assertCompilesTo("[0, 1, 2, 3, 4, 5, 6, 7, 8, 9]" + slice, (Value) compileExpression(expected));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("a step of zero selects no elements")
        @ValueSource(strings = { "[1, 2, 3][::0]", "[1, 2, 3][1:2:0]", "[1, 2, 3][-1::0]", "[][::0]" })
        void whenTheStepIsZeroThenTheSliceIsEmpty(String expr) {
            assertCompilesTo(expr, Value.EMPTY_ARRAY);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("slice on non-array returns errors")
        @ValueSource(strings = { "{\"a\": 1}[1:3]", "42[1:3]", "\"hello\"[1:3]", "true[1:3]", "null[1:3]", "42[::0]" })
        void nonArrayReturnsError(String expr) {
            val result = compileExpression(expr);
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Nested
        @DisplayName("on PureOperator (runtime)")
        class OnPure {

            @Test
            @DisplayName("variable slice compiles to pure")
            void variableSliceCompilesToPure() {
                assertCompilesTo("resource[1:3]", PureOperator.class);
            }

            @Test
            @DisplayName("variable slice evaluates correctly")
            void variableSliceEvaluatesCorrectly() {
                val resourceData = array(Value.of(10), Value.of(20), Value.of(30), Value.of(40));
                assertPureEvaluatesToWithResource("resource[1:3]", resourceData, array(Value.of(20), Value.of(30)));
            }

            @Test
            @DisplayName("variable slice with a step of zero is empty")
            void variableSliceWithStepZeroIsEmpty() {
                val resourceData = array(Value.of(10), Value.of(20), Value.of(30), Value.of(40));
                assertPureEvaluatesToWithResource("resource[::0]", resourceData, Value.EMPTY_ARRAY);
            }
        }
    }

    @Nested
    @DisplayName("ExpressionStep")
    class ExpressionStepTests {

        @MethodSource
        @DisplayName("on Value")
        @ParameterizedTest(name = "{0}")
        void onValue(String description, String expr, Value expected) {
            assertCompilesTo(expr, expected);
        }

        static Stream<Arguments> onValue() {
            return Stream.of(arguments("dynamic index [(0)]", "[10, 20, 30][(0)]", Value.of(10)),
                    arguments("calculated index [(1+1)]", "[10, 20, 30][(1+1)]", Value.of(30)),
                    arguments("negative dynamic index [(-1)]", "[10, 20, 30][(-1)]", Value.of(30)),
                    arguments("dynamic key [(\"a\")]", "{\"a\": 1, \"b\": 2}[(\"a\")]", Value.of(1)),
                    arguments("calculated key [(\"a\" + \"b\")]", "{\"ab\": 42}[(\"a\" + \"b\")]", Value.of(42)),
                    arguments("missing key returns undefined", "{\"a\": 1}[(\"missing\")]", Value.UNDEFINED),
                    arguments("array projection with dynamic key", "[{\"x\": 1}, {\"x\": 2}][(\"x\")]",
                            array(Value.of(1), Value.of(2))));
        }

        @Test
        @DisplayName("invalid type returns errors")
        void invalidTypeReturnsError() {
            val result = compileExpression("[1, 2, 3][(true)]");
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Nested
        @DisplayName("on PureOperator (runtime)")
        class OnPure {

            @Test
            @DisplayName("variable expression step compiles to pure")
            void variableExpressionStepCompilesToPure() {
                assertCompilesTo("resource[(0)]", PureOperator.class);
            }

            @Test
            @DisplayName("variable expression step evaluates correctly")
            void variableExpressionStepEvaluatesCorrectly() {
                val resourceData = array(Value.of("a"), Value.of("b"), Value.of("c"));
                assertPureEvaluatesToWithResource("resource[(1)]", resourceData, Value.of("b"));
            }
        }
    }

    @Nested
    @DisplayName("ConditionStep")
    class ConditionStepTests {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("on Value: constant folds")
        void onValue(String description, String expr, Value expected) {
            val result = compileExpression(expr);
            if (expected instanceof ArrayValue arr && result instanceof ArrayValue resArr) {
                assertThat(resArr).containsExactlyInAnyOrderElementsOf(arr);
            } else {
                assertThat(result).isEqualTo(expected);
            }
        }

        static Stream<Arguments> onValue() {
            return Stream.of(
                    arguments("greater than [?(@ > 3)]", "[1, 2, 3, 4, 5][?(@ > 3)]", array(Value.of(4), Value.of(5))),
                    arguments("less than [?(@ < 3)]", "[1, 2, 3, 4, 5][?(@ < 3)]", array(Value.of(1), Value.of(2))),
                    arguments("equals [?(@ == 2)]", "[1, 2, 3, 2, 1][?(@ == 2)]", array(Value.of(2), Value.of(2))),
                    arguments("by index [?(# > 2)]", "[10, 20, 30, 40, 50][?(# > 2)]",
                            array(Value.of(40), Value.of(50))),
                    arguments("all true [?(true)]", "[1, 2, 3][?(true)]", array(Value.of(1), Value.of(2), Value.of(3))),
                    arguments("all false [?(false)]", "[1, 2, 3][?(false)]", Value.EMPTY_ARRAY),
                    arguments("empty array", "[][?(@ > 0)]", Value.EMPTY_ARRAY),
                    arguments("object filtering", "{\"a\": 1, \"b\": 2, \"c\": 3}[?(@ > 1)]",
                            array(Value.of(2), Value.of(3))),
                    arguments("compound condition", "[1, 2, 3, 4, 5][?(@ > 1 && @ < 5)]",
                            array(Value.of(2), Value.of(3), Value.of(4))));
        }

        @Test
        @DisplayName("condition on scalar returns errors")
        void onScalarReturnsError() {
            val result = compileExpression("42[?(@ > 0)]");
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Nested
        @DisplayName("on PureOperator (runtime)")
        class OnPure {

            @Test
            @DisplayName("variable condition compiles to pure")
            void variableConditionCompilesToPure() {
                assertCompilesTo("resource[?(@ > 0)]", PureOperator.class);
            }

            @Test
            @DisplayName("variable condition evaluates correctly")
            void variableConditionEvaluatesCorrectly() {
                val resourceData = array(Value.of(1), Value.of(2), Value.of(3), Value.of(4));
                assertPureEvaluatesToWithResource("resource[?(@ > 2)]", resourceData, array(Value.of(3), Value.of(4)));
            }
        }
    }

    @Nested
    @DisplayName("RecursiveKeyStep")
    class RecursiveKeyStepTests {

        @MethodSource
        @DisplayName("on Value")
        @ParameterizedTest(name = "{0}")
        void onValue(String description, String expr, int expectedSize) {
            val result = compileExpression(expr);
            assertThat(result).isInstanceOf(ArrayValue.class);
            assertThat((ArrayValue) result).hasSize(expectedSize);
        }

        static Stream<Arguments> onValue() {
            return Stream.of(arguments("simple object", "{\"a\": 1, \"b\": 2}..a", 1),
                    arguments("nested objects", "{\"a\": {\"a\": 1}}..a", 2),
                    arguments("array of objects", "[{\"x\": 1}, {\"x\": 2}]..x", 2),
                    arguments("deep nesting", "{\"x\": {\"y\": {\"z\": 42}}}..z", 1));
        }

        @Test
        @DisplayName("key not found returns empty")
        void keyNotFoundReturnsEmpty() {
            assertCompilesTo("{\"a\": 1}..b", Value.EMPTY_ARRAY);
        }

        @Nested
        @DisplayName("on PureOperator (runtime)")
        class OnPure {

            @Test
            @DisplayName("variable recursive key compiles to pure")
            void variableRecursiveKeyCompilesToPure() {
                assertCompilesTo("resource..name", PureOperator.class);
            }

            @Test
            @DisplayName("variable recursive key evaluates correctly")
            void variableRecursiveKeyEvaluatesCorrectly() {
                val resourceData = obj("items", array(obj("name", Value.of("a")), obj("name", Value.of("b"))));
                assertPureEvaluatesToWithResource("resource..name", resourceData, array(Value.of("a"), Value.of("b")));
            }
        }
    }

    @Nested
    @DisplayName("RecursiveIndexStep")
    class RecursiveIndexStepTests {

        @MethodSource
        @DisplayName("on Value")
        @ParameterizedTest(name = "{0}")
        void onValue(String description, String expr, int expectedSize) {
            val result = compileExpression(expr);
            assertThat(result).isInstanceOf(ArrayValue.class);
            assertThat((ArrayValue) result).hasSize(expectedSize);
        }

        static Stream<Arguments> onValue() {
            return Stream.of(arguments("finds first element", "[10, 20, 30]..[0]", 1),
                    arguments("nested arrays", "[[1, 2], [3, 4]]..[0]", 3),
                    arguments("object with arrays", "{\"a\": [1, 2], \"b\": [3, 4]}..[0]", 2));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("compiles to the expected value")
        @MethodSource("whenCompiledThenFoldsToExpectedValueCases")
        void whenCompiledThenFoldsToExpectedValue(String description, String source, Value expected) {
            assertCompilesTo(source, expected);
        }

        static Stream<Arguments> whenCompiledThenFoldsToExpectedValueCases() {
            return Stream.of(arguments("negative index works", "[10, 20, 30]..[-1]", array(Value.of(30))),
                    arguments("empty array returns empty", "[]..[0]", Value.EMPTY_ARRAY),
                    arguments("out of bounds returns empty", "[1, 2]..[5]", Value.EMPTY_ARRAY));
        }

        @Nested
        @DisplayName("on PureOperator (runtime)")
        class OnPure {

            @Test
            @DisplayName("variable recursive index compiles to pure")
            void variableRecursiveIndexCompilesToPure() {
                assertCompilesTo("resource..[0]", PureOperator.class);
            }

            @Test
            @DisplayName("variable recursive index evaluates correctly")
            void variableRecursiveIndexEvaluatesCorrectly() {
                val resourceData = array(Value.of(10), Value.of(20));
                assertPureEvaluatesToWithResource("resource..[0]", resourceData, array(Value.of(10)));
            }
        }
    }

    @Nested
    @DisplayName("RecursiveWildcardStep")
    class RecursiveWildcardStepTests {

        @MethodSource
        @DisplayName("on Value")
        @ParameterizedTest(name = "{0}")
        void onValue(String description, String expr, int expectedSize) {
            val result = compileExpression(expr);
            assertThat(result).isInstanceOf(ArrayValue.class);
            assertThat((ArrayValue) result).hasSize(expectedSize);
        }

        static Stream<Arguments> onValue() {
            return Stream.of(arguments("flat array", "[1, 2, 3]..*", 3),
                    arguments("nested structure", "{\"a\": 1, \"b\": {\"c\": 2}}..*", 3));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("compiles to the expected value")
        @MethodSource("whenCompiledThenFoldsToExpectedValueCases")
        void whenCompiledThenFoldsToExpectedValue(String description, String source, Value expected) {
            assertCompilesTo(source, expected);
        }

        static Stream<Arguments> whenCompiledThenFoldsToExpectedValueCases() {
            return Stream.of(arguments("empty object returns empty", "{}..*", Value.EMPTY_ARRAY),
                    arguments("empty array returns empty", "[]..*", Value.EMPTY_ARRAY));
        }

        @Nested
        @DisplayName("on PureOperator (runtime)")
        class OnPure {

            @Test
            @DisplayName("variable recursive wildcard compiles to pure")
            void variableRecursiveWildcardCompilesToPure() {
                assertCompilesTo("resource..*", PureOperator.class);
            }

            @Test
            @DisplayName("variable recursive wildcard evaluates correctly")
            void variableRecursiveWildcardEvaluatesCorrectly() {
                val resourceData = array(Value.of(1), Value.of(2));
                assertPureEvaluatesToWithResource("resource..*", resourceData, array(Value.of(1), Value.of(2)));
            }
        }
    }

    @Nested
    @DisplayName("Unions and slices for the policy index")
    class UnionsAndSlicesForThePolicyIndex {

        @ParameterizedTest(name = "{0} and {1}")
        @DisplayName("unions and slices that select the same are one operand for the policy index")
        @CsvSource(delimiter = '|', textBlock = """
                subject[2, 3]       | subject[ 2 , 3 ]
                subject[3, 2, 2]    | subject[2, 3]
                subject[0, 1]       | subject[1, 0]
                subject[-1, 0, -1]  | subject[0, -1]
                subject["a", "b"]   | subject[ "a" , "b" ]
                subject["a", "a", "b"] | subject["a", "b"]
                subject["a", "b", "a"] | subject["a", "b"]
                subject[1:3]        | subject[ 1 : 3 ]
                subject[1:]         | subject[1::]
                subject[1:]         | subject[1::1]
                subject[:3]         | subject[:3:1]
                subject[::-1]       | subject[ : : -1 ]
                """)
        void whenTwoStepsSelectTheSameThenTheyAreSemanticallyEqual(String firstSource, String secondSource) {
            val first  = (PureOperator) compileExpression(firstSource);
            val second = (PureOperator) compileExpression(secondSource);
            assertThat(first).satisfies(f -> assertThat(f.semanticEquals(second)).isTrue(),
                    f -> assertThat(second.semanticEquals(f)).isTrue(),
                    f -> assertThat(f.semanticHash()).isEqualTo(second.semanticHash()));
        }

        @ParameterizedTest(name = "{0} and {1}")
        @DisplayName("unions and slices that do not select the same are distinct operands")
        @CsvSource(delimiter = '|', textBlock = """
                subject[0, 1]       | subject[0, 2]
                subject[0, 1]       | subject[0, -1]
                subject[0, 1]       | subject[0, 1, 2]
                subject[0, 1]       | action[0, 1]
                subject["a", "b"]   | subject["b", "a"]
                subject["a", "b"]   | subject["a", "c"]
                subject["a", "b"]   | action["a", "b"]
                subject[1:3]        | subject[1:4]
                subject[1:3]        | subject[2:3]
                subject[1:3]        | subject[1:3:2]
                subject[1:3]        | action[1:3]
                subject[1:]         | subject[:1]
                subject[1:]         | subject[1::2]
                subject[::-1]       | subject[::1]
                """)
        void whenTwoStepsDoNotSelectTheSameThenTheyAreNotSemanticallyEqual(String firstSource, String secondSource) {
            val first  = (PureOperator) compileExpression(firstSource);
            val second = (PureOperator) compileExpression(secondSource);
            assertThat(first).satisfies(f -> assertThat(f.semanticEquals(second)).isFalse(),
                    f -> assertThat(second.semanticEquals(f)).isFalse());
        }
    }

    @Nested
    @DisplayName("Error Propagation")
    class ErrorPropagationTests {

        private static final Value ERROR = Value.error("test errors");

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("step on errors propagates errors")
        void stepOnErrorPropagatesError(String description, Value result) {
            assertThat(result).isInstanceOf(ErrorValue.class).extracting(v -> ((ErrorValue) v).message())
                    .isEqualTo("test errors");
        }

        static Stream<Arguments> stepOnErrorPropagatesError() {
            return Stream.of(arguments("key step", StepCompiler.applyKeyStep(ERROR, "key")),
                    arguments("index step", StepCompiler.applyIndexStep(ERROR, 0, null)),
                    arguments("wildcard step", StepCompiler.applyWildcardStep(ERROR, null)),
                    arguments("index union step", StepCompiler.applyIndexUnionStep(ERROR, List.of(0, 1), null)),
                    arguments("attribute union step",
                            StepCompiler.applyAttributeUnionStep(ERROR, List.of("a", "b"), null)));
        }
    }

    @Nested
    @DisplayName("Expression and condition steps by where their operands come from")
    class StepsByTheOriginOfTheirOperands {

        private static final Value NUMBERS = array(Value.of(10), Value.of(20), Value.of(30));

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("when the base or the expression of a step is read at evaluation then the step selects the same")
        void whenOperandsAreReadAtEvaluationThenTheStepSelectsTheSame(String expression, Value expected) {
            val subject = obj("numbers", NUMBERS, "index", Value.of(1), "limit", Value.of(15));
            val result  = evaluate(expression).withSubject(subject).with("test.attr", NUMBERS).value();
            assertThat(result).isEqualTo(expected);
        }

        static Stream<Arguments> whenOperandsAreReadAtEvaluationThenTheStepSelectsTheSame() {
            val second     = Value.of(20);
            val aboveLimit = array(Value.of(20), Value.of(30));
            return Stream.of(arguments("[10, 20, 30][(1)]", second), arguments("[10, 20, 30][(subject.index)]", second),
                    arguments("subject.numbers[(1)]", second), arguments("subject.numbers[(subject.index)]", second),
                    arguments("<test.attr>[(1)]", second), arguments("<test.attr>[(subject.index)]", second),
                    arguments("[10, 20, 30][?(true)]", NUMBERS), arguments("[10, 20, 30][?(@ > 15)]", aboveLimit),
                    arguments("[10, 20, 30][?(@ > subject.limit)]", aboveLimit),
                    arguments("subject.numbers[?(true)]", NUMBERS),
                    arguments("subject.numbers[?(@ > subject.limit)]", aboveLimit),
                    arguments("<test.attr>[?(true)]", NUMBERS),
                    arguments("<test.attr>[?(@ > subject.limit)]", aboveLimit));
        }
    }

    @Nested
    @DisplayName("Steps whose expression reads an attribute")
    class StepsWhoseExpressionReadsAnAttribute {

        @ParameterizedTest(name = "{0}")
        @MethodSource
        @DisplayName("when the expression or condition of a step reads an attribute then the expression is refused at the step")
        void whenTheExpressionOrConditionOfAStepReadsAnAttributeThenTheExpressionIsRefusedAtTheStep(String expression,
                String message, int start, int end) {
            final ThrowingCallable compile = () -> compileExpression(expression);

            assertThatThrownBy(compile).isInstanceOfSatisfying(SaplCompilerException.class,
                    refusal -> assertThat(refusal).hasMessage(message).extracting(SaplCompilerException::getLocation)
                            .satisfies(location -> assertThat(location).isNotNull()
                                    .extracting(SourceLocation::start, SourceLocation::end)
                                    .containsExactly(start, end)));
        }

        static Stream<Arguments> whenTheExpressionOrConditionOfAStepReadsAnAttributeThenTheExpressionIsRefusedAtTheStep() {
            return Stream.of(arguments("subject[(<test.attr>)]", StepCompiler.ERROR_EXPRESSION_READS_ATTRIBUTES, 8, 21),
                    arguments("[1, 2][(<test.attr>)]", StepCompiler.ERROR_EXPRESSION_READS_ATTRIBUTES, 7, 20),
                    arguments("(1 / 0)[(<test.attr>)]", StepCompiler.ERROR_EXPRESSION_READS_ATTRIBUTES, 8, 21),
                    arguments("<test.base>[(<test.attr>)]", StepCompiler.ERROR_EXPRESSION_READS_ATTRIBUTES, 12, 25),
                    arguments("subject[(1 + <test.attr>)]", StepCompiler.ERROR_EXPRESSION_READS_ATTRIBUTES, 8, 25),
                    arguments("subject[?(<test.attr>)]", StepCompiler.ERROR_CONDITION_READS_ATTRIBUTES, 8, 22),
                    arguments("[1, 2][?(@ > <test.attr>)]", StepCompiler.ERROR_CONDITION_READS_ATTRIBUTES, 7, 25),
                    arguments("(1 / 0)[?(<test.attr>)]", StepCompiler.ERROR_CONDITION_READS_ATTRIBUTES, 8, 22),
                    arguments("<test.base>[?(<test.attr>)]", StepCompiler.ERROR_CONDITION_READS_ATTRIBUTES, 12, 26));
        }
    }
}
