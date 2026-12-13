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
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.Value;
import io.sapl.util.SaplTesting;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.util.SaplTesting.array;
import static io.sapl.util.SaplTesting.assertPureEvaluatesToWithSubject;
import static io.sapl.util.SaplTesting.compileExpression;
import static io.sapl.util.SaplTesting.evaluateExpression;
import static io.sapl.util.SaplTesting.obj;
import static io.sapl.util.SaplTesting.parseExpression;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Tests for filter expressions (|- operator) and subtemplates (:: operator).
 * <p>
 * NOTE: These tests are expected to FAIL until FilterOperation is implemented.
 * They are ported from sapl-pdp FilterCompilerTests.java to serve as a
 * specification.
 */
@DisplayName("Filter Expressions")
class FilterExpressionTests {

    @Nested
    @DisplayName("Basic Filter Operations")
    class BasicFilterOperations {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("when basic filter applied then produces expected result")
        void whenBasicFilterAppliedThenProducesExpectedResult(String description, String expression, Value expected) {
            assertEvaluatesTo(expression, expected);
        }

        // @formatter:off
        static Stream<Arguments> whenBasicFilterAppliedThenProducesExpectedResult() {
            return Stream.of(
                // NOTE: These require filter.blacken function. They will fail without it.
                arguments("Blacken filter on string",
                    """
                    "secret" |- filter.blacken
                    """,
                    Value.of("XXXXXX")),
                arguments("Blacken filter on longer string",
                    """
                    "password" |- filter.blacken
                    """,
                    Value.of("XXXXXXXX")),
                // Simple value transforms
                arguments("Filter on number works", "42 |- simple.doubleValue", Value.of(84)),
                arguments("Filter on Boolean works", "true |- simple.negate", Value.FALSE));
        }
        // @formatter:on

        @Test
        @DisplayName("filter.remove on object returns undefined")
        void whenRemoveFilterOnObjectThenReturnsUndefined() {
            assertEvaluatesTo("{} |- filter.remove", Value.UNDEFINED);
        }

        @Test
        @DisplayName("filter.remove on null returns undefined")
        void whenRemoveFilterOnNullThenReturnsUndefined() {
            assertEvaluatesTo("null |- filter.remove", Value.UNDEFINED);
        }
    }

    @Nested
    @DisplayName("Each Filter Operations")
    class EachFilterOperations {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("when each filter applied then produces expected result")
        void whenEachFilterAppliedThenProducesExpectedResult(String description, String expression, Value expected) {
            assertEvaluatesTo(expression, expected);
        }

        static Stream<Arguments> whenEachFilterAppliedThenProducesExpectedResult() {
            return Stream.of(
                    arguments("Each removes all elements", "[null, 5] |- each filter.remove", Value.EMPTY_ARRAY),
                    arguments("Empty array unchanged", "[] |- each filter.remove", Value.EMPTY_ARRAY),
                    arguments("Each doubles numbers", "[1, 2, 3] |- each simple.doubleValue",
                            Value.ofArray(Value.of(2), Value.of(4), Value.of(6))),
                    arguments("Each removes all returns empty", "[null, null, null] |- each filter.remove",
                            Value.EMPTY_ARRAY),
                    arguments("Each negates booleans", "[true, false, true] |- each simple.negate",
                            Value.ofArray(Value.FALSE, Value.TRUE, Value.FALSE)));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("when each is applied to an undefined value then the result is undefined")
        @ValueSource(strings = { """
                undefined |- each filter.replace("x")
                """, """
                subject.missing |- each filter.replace("x")
                """, """
                subject.missing |- { each @ : filter.replace("x") }
                """, """
                subject.missing |- each filter.replace(1 / 0)
                """ })
        void whenEachIsAppliedToAnUndefinedValueThenTheResultIsUndefined(String expression) {
            assertEvaluatesTo(expression, Value.UNDEFINED);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("when each is applied to an attribute that is undefined then the result is undefined")
        @ValueSource(strings = { """
                <a.attr> |- each filter.replace("x")
                """, """
                <a.attr> |- { each @ : filter.replace("x") }
                """, """
                <a.attr> |- each filter.replace(<b.attr>)
                """ })
        void whenEachIsAppliedToAnAttributeThatIsUndefinedThenTheResultIsUndefined(String expression) {
            val result = SaplTesting.evaluate(expression).with("a.attr", Value.UNDEFINED).with("b.attr", Value.of("y"))
                    .value();
            assertThat(result).isEqualTo(Value.UNDEFINED);
        }
    }

    @Nested
    @DisplayName("Extended Filter Operations")
    class ExtendedFilterOperations {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("when extended filter applied then produces expected result")
        void whenExtendedFilterAppliedThenProducesExpectedResult(String description, String expression,
                Value expected) {
            assertEvaluatesTo(expression, expected);
        }

        // @formatter:off
        static Stream<Arguments> whenExtendedFilterAppliedThenProducesExpectedResult() {
            return Stream.of(
                arguments("Extended filter with single statement",
                    """
                    "test" |- { @ : filter.blacken }
                    """,
                    Value.of("XXXX")),
                arguments("Extended filter with multiple statements",
                        "5 |- { @ : simple.doubleValue, @ : simple.doubleValue }",
                        Value.of(20)),
                arguments("Extended filter replace value",
                        """
                        "old" |- { @ : filter.replace("new") }
                        """,
                        Value.of("new")),
                arguments("Extended filter with target path filters field",
                    """
                    { "name": "secret" } |- { @.name : filter.blacken }
                    """,
                    Value.ofObject(Map.of("name", Value.of("XXXXXX")))),
                arguments("Extended filter with target path removes field",
                    """
                    { "name": "test", "age": 42 } |- { @.name : filter.remove }
                    """,
                    Value.ofObject(Map.of("age", Value.of(42)))),
                arguments("Extended filter with index path transforms element",
                    "[1, 2, 3] |- { @[1] : simple.doubleValue }",
                    Value.ofArray(Value.of(1), Value.of(4), Value.of(3))),
                arguments("Extended filter with index path removes element",
                    "[1, 2, 3] |- { @[1] : filter.remove }",
                    Value.ofArray(Value.of(1), Value.of(3))),
                arguments("Extended filter with slicing transforms range",
                    "[1, 2, 3, 4, 5] |- { @[1:3] : simple.doubleValue }",
                    Value.ofArray(Value.of(1), Value.of(4), Value.of(6), Value.of(4), Value.of(5))));
        }
        // @formatter:on

        @Test
        @DisplayName("a dynamic index that is not an exact int is out of bounds and leaves the array unchanged")
        void whenDynamicFilterIndexNotIntegerThenArrayUnchanged() {
            assertEvaluatesTo("[10, 20, 30] |- { @[(4294967296)] : filter.remove }",
                    Value.ofArray(Value.of(10), Value.of(20), Value.of(30)));
        }
    }

    @Nested
    @DisplayName("Wildcard Filters")
    class WildcardFilters {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("when wildcard filter applied then produces expected result")
        void whenWildcardFilterAppliedThenProducesExpectedResult(String description, String expression,
                Value expected) {
            assertEvaluatesTo(expression, expected);
        }

        // @formatter:off
        static Stream<Arguments> whenWildcardFilterAppliedThenProducesExpectedResult() {
            return Stream.of(
                arguments("Wildcard filter on object applies to all fields",
                    """
                    { "a": 10, "b": 20 } |- { @.* : simple.doubleValue }
                    """,
                    Value.ofObject(Map.of("a", Value.of(20), "b", Value.of(40)))),
                arguments("Wildcard filter removes all fields",
                    """
                    { "a": 1, "b": 2 } |- { @.* : filter.remove }
                    """,
                    Value.EMPTY_OBJECT));
        }
        // @formatter:on
    }

    @Nested
    @DisplayName("Condition Step Filters")
    class ConditionStepFilters {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("when condition step filter applied then produces expected result")
        void whenConditionStepFilterAppliedThenProducesExpectedResult(String description, String expression,
                Value expected) {
            assertEvaluatesTo(expression, expected);
        }

        static Stream<Arguments> whenConditionStepFilterAppliedThenProducesExpectedResult() {
            return Stream.of(
                    arguments("Condition step with constant true applies to all",
                            "[1, 2, 3, 4, 5] |- { @[?(true)] : simple.doubleValue }",
                            Value.ofArray(Value.of(2), Value.of(4), Value.of(6), Value.of(8), Value.of(10))),
                    arguments("Condition step with constant false leaves unchanged",
                            "[1, 2, 3, 4, 5] |- { @[?(false)] : simple.doubleValue }",
                            Value.ofArray(Value.of(1), Value.of(2), Value.of(3), Value.of(4), Value.of(5))),
                    arguments("Condition step removes matching elements",
                            "[1, 2, 3, 4, 5] |- { @[?(true)] : filter.remove }", Value.EMPTY_ARRAY));
        }
    }

    @Nested
    @DisplayName("Index Union Filters")
    class IndexUnionFilters {

        @Test
        @DisplayName("Index union removes array elements at union indices")
        void whenIndexUnionFilterAppliedThenRemovesCorrectElements() {
            val expression = """
                    [ [0,1,2,3], [1,1,2,3], [2,1,2,3], [3,1,2,3], [4,1,2,3] ] |- { @[1,3] : filter.remove }
                    """;
            val expected   = Value.ofArray(Value.ofArray(Value.of(0), Value.of(1), Value.of(2), Value.of(3)),
                    Value.ofArray(Value.of(2), Value.of(1), Value.of(2), Value.of(3)),
                    Value.ofArray(Value.of(4), Value.of(1), Value.of(2), Value.of(3)));
            assertEvaluatesTo(expression, expected);
        }
    }

    @Nested
    @DisplayName("Attribute Union Filters")
    class AttributeUnionFilters {

        @Test
        @DisplayName("Attribute union removes fields in union")
        void whenAttributeUnionFilterAppliedThenRemovesCorrectFields() {
            val expression = """
                    { "a" : 1, "b" : 2, "c" : 3, "d" : 4 } |- { @["b" , "d"] : filter.remove }
                    """;
            val expected   = json("{ \"a\" : 1, \"c\" : 3 }");
            assertEvaluatesTo(expression, expected);
        }
    }

    @Nested
    @DisplayName("Extended Filter Grammar Validation")
    class ExtendedFilterGrammarValidation {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("Empty path in extended filter statement is rejected by parser")
        void whenEmptyPathInExtendedFilterThenParserRejects(String description, String expression) {
            assertThatThrownBy(() -> parseExpression(expression)).isInstanceOf(RuntimeException.class);
        }

        static Stream<Arguments> whenEmptyPathInExtendedFilterThenParserRejects() {
            return Stream.of(arguments("Single statement with empty path", "\"test\" |- { : filter.blacken }"),
                    arguments("Multiple statements with empty paths",
                            "5 |- { : simple.doubleValue, : simple.doubleValue }"),
                    arguments("Replace with empty path", "\"old\" |- { : filter.replace(\"new\") }"),
                    arguments("Mixed empty and valid paths", "5 |- { @ : simple.doubleValue, : simple.doubleValue }"));
        }
    }

    @Nested
    @DisplayName("Filter Error Cases")
    class FilterErrorCases {

        @MethodSource
        @ParameterizedTest(name = "{0}, {1}")
        @DisplayName("when error condition then produces error")
        void whenErrorConditionThenProducesError(String description, String expression) {
            val result = evaluate(expression);
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        static Stream<Arguments> whenErrorConditionThenProducesError() {
            return Stream.of(arguments("Error propagates from parent", "(10/0) |- filter.remove"),
                    arguments("Extended filter errors in parent propagates", "(10/0) |- { @ : filter.remove }"),
                    arguments("An argument error counts where the path selects nothing",
                            "[1, 2] |- { @[9] : filter.replace(1 / 0) }"),
                    arguments("An argument error counts where the path of each selects nothing",
                            "[1, 2] |- { each @[9] : filter.replace(1 / 0) }"),
                    arguments("An argument error counts for a subscription value whose path of each selects nothing",
                            "subject |- { each @[9] : filter.replace(1 / 0) }"));
        }

        // Blacklist semantics: path type mismatches return unchanged, not errors
        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("when path type mismatch then returns unchanged")
        void whenPathTypeMismatchThenReturnsUnchanged(String description, String expression, String expected) {
            val result = evaluate(expression);
            assertThat(result).isEqualTo(json(expected));
        }

        // @formatter:off
        static Stream<Arguments> whenPathTypeMismatchThenReturnsUnchanged() {
            return Stream.of(
                arguments("Extended filter key path on non-object",
                    "12 |- { @.field : filter.blacken }",
                    "12"),
                arguments("Extended filter index path out of bounds",
                        "[1, 2, 3] |- { @[10] : simple.doubleValue }",
                        "[1, 2, 3]"),
                arguments("Extended filter index path on non-array",
                    "{ a: \"abc\" } |- { @[0] : simple.doubleValue }",
                    "{ \"a\": \"abc\" }"),
                arguments("Extended filter slice on non-array",
                    """
                    "text" |- { @[1:3] : filter.blacken }
                    """,
                    """
                    "text"
                    """));
        }
        // @formatter:on
    }

    @Nested
    @DisplayName("Each Filter Error Short-Circuit")
    class EachFilterErrorShortCircuit {

        @Test
        @DisplayName("Each filter short-circuits on first type errors in array")
        void whenEachFilterEncountersTypeErrorThenShortCircuitsAndReturnsError() {
            // doubleValue requires number, "string" causes type errors. It should
            // short-circuit.
            val result = evaluate("""
                    [1, 2, "string", 4] |- each simple.doubleValue
                    """);
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("Each filter returns errors on first bad element not last")
        void whenEachFilterErrorOnFirstElementThenReturnsErrorImmediately() {
            // First element is a string, should errors immediately without processing rest
            val result = evaluate("""
                    ["bad", 2, 3, 4] |- each simple.doubleValue
                    """);
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("Each filter on object works")
        void whenEachFilterOnObjectThenFilterApplied() {
            // Each only works on arrays, not objects
            val result   = evaluate("""
                    {"a": 1, "b": 2, "c": 3} |- each simple.doubleValue
                    """);
            val expected = json("""
                    {"a": 2, "b": 4, "c": 6}
                    """);
            assertThat(result).isEqualTo(expected);
        }

        @Test
        @DisplayName("Negate filter short-circuits on non-Boolean in array")
        void whenNegateFilterEncountersNonBooleanThenShortCircuits() {
            // negate requires Boolean, number causes errors
            val result = evaluate("[true, false, 42, true] |- each simple.negate");
            assertThat(result).isInstanceOf(ErrorValue.class)
                    .satisfies(r -> assertThat(((ErrorValue) r).message()).contains("Boolean"));
        }

        @Test
        @DisplayName("Length filter short-circuits on invalid type")
        void whenLengthFilterEncountersInvalidTypeThenShortCircuits() {
            // length requires text or array, number causes errors
            val result = evaluate("[[1,2], \"hello\", 42, [3,4]] |- each simple.length");
            assertThat(result).isInstanceOf(ErrorValue.class)
                    .satisfies(r -> assertThat(((ErrorValue) r).message()).contains("text or array"));
        }
    }

    @Nested
    @DisplayName("Condition filter on a non-Boolean condition")
    class NonBooleanConditionFilter {

        @Test
        @DisplayName("an array filter condition that is non-Boolean fails closed instead of keeping the element")
        void whenArrayConditionNonBooleanThenError() {
            val result = evaluate("[1, 2, 3] |- { @[?(@)] : simple.doubleValue }");
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("an object filter condition that is non-Boolean fails closed instead of keeping the entry")
        void whenObjectConditionNonBooleanThenError() {
            val result = evaluate("{\"a\": 1, \"b\": 2} |- { @[?(@)] : simple.doubleValue }");
            assertThat(result).isInstanceOf(ErrorValue.class);
        }
    }

    @Nested
    @DisplayName("Subtemplate Operations")
    class SubtemplateOperations {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("when subtemplate applied then produces expected result")
        void whenSubtemplateAppliedThenProducesExpectedResult(String description, String expression, Value expected) {
            assertEvaluatesTo(expression, expected);
        }

        // @formatter:off
        static Stream<Arguments> whenSubtemplateAppliedThenProducesExpectedResult() {
            return Stream.of(
                // Scalar parent: @ = scalar, # = undefined, returns single transformed value
                arguments("Subtemplate on simple value wraps in object",
                    """
                    42 :: { "value": @ }
                    """,
                    Value.ofObject(Map.of("value", Value.of(42)))),
                arguments("Subtemplate with multiple fields",
                    """
                    5 :: { "original": @, "doubled": @ * 2 }
                    """,
                    Value.ofObject(Map.of("original", Value.of(5), "doubled", Value.of(10)))),
                arguments("Subtemplate with arithmetic operations",
                    """
                    10 :: { "half": @ / 2, "double": @ * 2 }
                    """,
                    Value.ofObject(Map.of("half", Value.of(5), "double", Value.of(20)))),
                arguments("Subtemplate with nested object construction",
                    """
                    42 :: { "data": { "value": @, "squared": @ * @ } }
                    """,
                    Value.ofObject(Map.of("data",
                            Value.ofObject(Map.of("value", Value.of(42), "squared", Value.of(1764)))))),

                // Array parent: @ = element, # = index, returns array of transformed values
                arguments("Subtemplate on array maps over each element",
                    """
                    [1, 2, 3] :: { "num": @ }
                    """,
                    Value.ofArray(Value.ofObject(Map.of("num", Value.of(1))),
                            Value.ofObject(Map.of("num", Value.of(2))),
                            Value.ofObject(Map.of("num", Value.of(3))))),
                arguments("Subtemplate on empty array returns empty",
                    """
                    [] :: { "value": @ }
                    """,
                    Value.EMPTY_ARRAY),

                // Object parent: @ = entry value, # = entry key, returns array of transformed values
                arguments("Subtemplate on object extracts values",
                    """
                    { "name": "Alice", "age": 30 } :: @
                    """,
                    Value.ofArray(Value.of("Alice"), Value.of(30))),
                arguments("Subtemplate on object extracts keys",
                    """
                    { "name": "Alice", "age": 30 } :: #
                    """,
                    Value.ofArray(Value.of("name"), Value.of("age"))),
                arguments("Subtemplate on object wraps values in object",
                    """
                    { "a": 1, "b": 2 } :: { "key": #, "value": @ }
                    """,
                    Value.ofArray(Value.ofObject(Map.of("key", Value.of("a"), "value", Value.of(1))),
                            Value.ofObject(Map.of("key", Value.of("b"), "value", Value.of(2))))));
        }
        // @formatter:on

        @Test
        @DisplayName("Subtemplate on undefined returns undefined")
        void whenSubtemplateOnUndefinedThenReturnsUndefined() {
            assertEvaluatesTo("""
                    undefined :: { "name": "foo" }
                    """, Value.UNDEFINED);
        }

        @Test
        @DisplayName("Subtemplate on filtered array maps over filtered elements")
        void whenSubtemplateOnFilteredArrayThenMapsOverFilteredElements() {
            val expression = """
                    [ { "key1": 1, "key2": 2 }, { "key1": 3, "key2": 4 }, { "key1": 5, "key2": 6 } ]
                    [?(@.key1 > 2)] :: { "key20": @.key2 }
                    """;
            val expected   = Value.ofArray(Value.ofObject(Map.of("key20", Value.of(4))),
                    Value.ofObject(Map.of("key20", Value.of(6))));
            assertEvaluatesTo(expression, expected);
        }
    }

    @Nested
    @DisplayName("Subtemplate Error Cases")
    class SubtemplateErrorCases {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("when subtemplate with error then produces error")
        void whenSubtemplateWithErrorThenProducesError(String description, String expression) {
            val result = evaluate(expression);
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        // @formatter:off
        static Stream<Arguments> whenSubtemplateWithErrorThenProducesError() {
            return Stream.of(
                arguments("Subtemplate errors propagates from parent",
                    """
                    (10/0) :: { "value": @ }
                    """),
                arguments("Subtemplate propagates division by zero errors",
                    """
                    (10/0) :: { "name": "foo" }
                    """));
        }
        // @formatter:on
    }

    @Nested
    @DisplayName("The relative location in the arguments of a filter statement")
    class RelativeLocationInArgumentsOfFilterStatement {

        private static final String CASES = """
                [10, 20, 30] <=> @[*] : filter.replace(#) <=> [0, 1, 2]
                {"a": 1, "b": 2} <=> @.* : filter.replace(#) <=> {"a": "a", "b": "b"}
                {"a": 1, "b": 2} <=> @.b : filter.replace(#) <=> {"a": 1, "b": "b"}
                [10, 20, 30] <=> @[1] : filter.replace(#) <=> [10, 1, 30]
                [10, 20, 30] <=> @[-1] : filter.replace(#) <=> [10, 20, 2]
                [10, 20, 30] <=> @[0, 2] : filter.replace(#) <=> [0, 20, 2]
                {"a": 1, "b": 2, "c": 3} <=> @["a", "c"] : filter.replace(#) <=> {"a": "a", "b": 2, "c": "c"}
                [10, 20, 30, 40] <=> @[1:3] : filter.replace(#) <=> [10, 1, 2, 40]
                [10, 20, 30] <=> @[?(@ > 10)] : filter.replace(#) <=> [10, 1, 2]
                {"a": 1, "b": 2} <=> @[?(@ > 1)] : filter.replace(#) <=> {"a": 1, "b": "b"}
                [10, 20, 30] <=> @[(1)] : filter.replace(#) <=> [10, 1, 30]
                {"a": 1} <=> @[("a")] : filter.replace(#) <=> {"a": "a"}
                {"x": {"key": 1}, "key": 2} <=> @..key : filter.replace(#) <=> {"x": {"key": "key"}, "key": "key"}
                [[10, 20], [30]] <=> @..[0] : filter.replace(#) <=> [0, [0]]
                {"a": [10, 20]} <=> @..* : filter.replace(#) <=> {"a": "a"}
                {"l": [{"v": 1}, {"v": 2}]} <=> @.l[*].v : filter.replace(#) <=> {"l": [{"v": "v"}, {"v": "v"}]}
                [10, 20] <=> @[*] : filter.replace(@ + #) <=> [10, 21]
                {"a": [10, 20]} <=> each @.a : filter.replace(#) <=> {"a": [0, 1]}
                {"a": 5} <=> each @.a : filter.replace(#) <=> {}
                """;

        @ParameterizedTest(name = "{0} |- '{' {1} '}'")
        @CsvSource(delimiterString = "<=>", textBlock = CASES)
        @DisplayName("when the filtered value is known then the relative location is the index or key of the part")
        void whenFilteredValueIsKnownThenRelativeLocationIsIndexOrKeyOfPart(String value, String statement,
                String expected) {
            assertThat(compileExpression("%s |- { %s }".formatted(value, statement)))
                    .isEqualTo(compileExpression(expected));
        }

        @CsvSource(delimiterString = "<=>", textBlock = CASES)
        @ParameterizedTest(name = "subject |- '{' {1} '}' with subject {0}")
        @DisplayName("when the filtered value is the subject then the relative location is the index or key of the part")
        void whenFilteredValueIsSubjectThenRelativeLocationIsIndexOrKeyOfPart(String value, String statement,
                String expected) {
            assertPureEvaluatesToWithSubject("subject |- { %s }".formatted(statement), (Value) compileExpression(value),
                    (Value) compileExpression(expected));
        }
    }

    @Nested
    @DisplayName("Filters as operands of the policy index")
    class FiltersAsOperandsOfThePolicyIndex {

        @ParameterizedTest(name = "{0} and {1}")
        @DisplayName("when two filters compute the same then they are semantically equal and have one hash")
        @CsvSource(delimiterString = "<=>", textBlock = """
                subject |- filter.remove <=> (  subject |- filter.remove)
                subject |- filter.replace(1) <=> subject |- filter.replace(1.0)
                subject |- filter.replace(1) <=> filter.replace(subject, 1)
                subject |- each filter.remove <=> (  subject |- each filter.remove)
                @ |- each simple.addValue(#) <=> @ |-   each simple.addValue( # )
                subject |- { @.a : filter.remove } <=> (  subject |- {@.a:filter.remove})
                subject |- { @.a : filter.remove } <=> subject |- { @["a"] : filter.remove }
                subject |- { @[1:] : filter.remove } <=> subject |- { @[1::1] : filter.remove }
                subject |- { @[(1)] : filter.remove } <=> subject |- { @[( 1 )] : filter.remove }
                subject |- { @[(action)] : filter.remove } <=> subject |- { @[( action )] : filter.remove }
                subject |- { @[?(@ > 1)] : filter.remove } <=> subject |- { @[?(1 < @)] : filter.remove }
                subject |- { @..a : filter.remove } <=> subject |- {  @..a : filter.remove  }
                subject |- { @..[1] : filter.remove } <=> subject |- {  @..[1] : filter.remove  }
                subject |- { @..* : filter.remove } <=> subject |- {  @..* : filter.remove  }
                subject |- { @[0, 1] : filter.remove } <=> subject |- {  @[0, 1] : filter.remove  }
                subject |- { @["a", "b"] : filter.remove } <=> subject |- {  @["a", "b"] : filter.remove  }
                subject |- { @.a : filter.remove, @.b : simple.doubleValue } <=> subject |- { @.a : filter.remove,   @.b : simple.doubleValue }
                subject |- { each @.a : filter.remove } <=> subject |- {   each @.a : filter.remove }
                @ |- { @.a : filter.replace(subject) } <=> (  @ |- { @.a : filter.replace(subject) })
                """)
        void whenTwoFiltersComputeTheSameThenTheyAreSemanticallyEqualAndHaveOneHash(String firstSource,
                String secondSource) {
            val first  = (PureOperator) compileExpression(firstSource);
            val second = (PureOperator) compileExpression(secondSource);
            assertThat(first).satisfies(f -> assertThat(f.semanticEquals(second)).isTrue(),
                    f -> assertThat(second.semanticEquals(f)).isTrue(),
                    f -> assertThat(f.semanticHash()).isEqualTo(second.semanticHash()));
        }

        @ParameterizedTest(name = "{0} and {1}")
        @DisplayName("when two filters do not compute the same then they are not semantically equal")
        @CsvSource(delimiterString = "<=>", textBlock = """
                subject |- filter.remove <=> action |- filter.remove
                subject |- filter.remove <=> subject |- simple.doubleValue
                subject |- filter.replace(1) <=> subject |- filter.replace(2)
                subject |- each filter.remove <=> subject |- filter.remove
                subject |- each filter.remove <=> action |- each filter.remove
                subject |- each filter.replace(1) <=> subject |- each filter.replace(2)
                subject |- each filter.remove <=> subject |- { @[*] : filter.remove }
                subject |- { @.a : filter.remove } <=> subject |- { @.b : filter.remove }
                subject |- { @.a : filter.remove } <=> action |- { @.a : filter.remove }
                subject |- { @.a : filter.remove } <=> subject |- { @.a : filter.replace(1) }
                subject |- { @.a : filter.remove } <=> subject |- { each @.a : filter.remove }
                subject |- { @.a : filter.remove } <=> subject |- { @..a : filter.remove }
                subject |- { @.a : filter.remove } <=> subject |- { @.a.a : filter.remove }
                subject |- { @[0] : filter.remove } <=> subject |- { @[1] : filter.remove }
                subject |- { @[0] : filter.remove } <=> subject |- { @..[0] : filter.remove }
                subject |- { @[*] : filter.remove } <=> subject |- { @..* : filter.remove }
                subject |- { @[0, 1] : filter.remove } <=> subject |- { @[0, 2] : filter.remove }
                subject |- { @["a", "b"] : filter.remove } <=> subject |- { @["a", "c"] : filter.remove }
                subject |- { @[1:] : filter.remove } <=> subject |- { @[2:] : filter.remove }
                subject |- { @[(1)] : filter.remove } <=> subject |- { @[(2)] : filter.remove }
                subject |- { @[(1)] : filter.remove } <=> subject |- { @[?(1)] : filter.remove }
                subject |- { @[(action)] : filter.remove } <=> subject |- { @[(resource)] : filter.remove }
                subject |- { @[?(@ > 1)] : filter.remove } <=> subject |- { @[?(@ > 2)] : filter.remove }
                subject |- { @.a : filter.remove, @.b : filter.remove } <=> subject |- { @.b : filter.remove, @.a : filter.remove }
                """)
        void whenTwoFiltersDoNotComputeTheSameThenTheyAreNotSemanticallyEqual(String firstSource, String secondSource) {
            val first  = (PureOperator) compileExpression(firstSource);
            val second = (PureOperator) compileExpression(secondSource);
            assertThat(first).satisfies(f -> assertThat(f.semanticEquals(second)).isFalse(),
                    f -> assertThat(second.semanticEquals(f)).isFalse());
        }
    }

    private static void assertEvaluatesTo(String expression, Value expected) {
        assertThat(evaluateExpression(expression)).isEqualTo(expected);
    }

    @Nested
    @DisplayName("Filters by where their operands come from")
    class FiltersByTheOriginOfTheirOperands {

        private static final Value NUMBERS = array(Value.of(1), Value.of(2));

        @ParameterizedTest(name = "{0}")
        @DisplayName("when an argument of an each filter is an error then the filter is an error")
        @ValueSource(strings = { "[1, 2] |- each filter.replace(1 / 0)", "subject |- each filter.replace(1 / 0)",
                "<test.attr> |- each filter.replace(1 / 0)" })
        void whenAnArgumentOfAnEachFilterIsAnErrorThenTheFilterIsAnError(String expression) {
            val result = SaplTesting.evaluate(expression).withSubject(NUMBERS).with("test.attr", NUMBERS).value();
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("when the value to filter is read at evaluation then the filter is applied to it")
        void whenTheValueToFilterIsReadAtEvaluationThenTheFilterIsAppliedToIt(String expression, Value expected) {
            val subject = obj("numbers", NUMBERS, "replacement", Value.of(7));
            val result  = SaplTesting.evaluate(expression).withSubject(subject).with("test.attr", NUMBERS).value();
            assertThat(result).isEqualTo(expected);
        }

        static Stream<Arguments> whenTheValueToFilterIsReadAtEvaluationThenTheFilterIsAppliedToIt() {
            val replaced     = array(Value.of(7), Value.of(7));
            val firstRemoved = array(Value.of(2));
            return Stream.of(arguments("[1, 2] |- each filter.replace(subject.replacement)", replaced),
                    arguments("subject.numbers |- each filter.replace(subject.replacement)", replaced),
                    arguments("<test.attr> |- each filter.replace(subject.replacement)", replaced),
                    arguments("[1, 2] |- { @[0] : filter.replace(subject.replacement) }",
                            array(Value.of(7), Value.of(2))),
                    arguments("subject.numbers |- { @[0] : filter.remove }", firstRemoved),
                    arguments("<test.attr> |- { @[0] : filter.remove }", firstRemoved));
        }
    }

    private static Value evaluate(String expression) {
        return (Value) evaluateExpression(expression);
    }

}
