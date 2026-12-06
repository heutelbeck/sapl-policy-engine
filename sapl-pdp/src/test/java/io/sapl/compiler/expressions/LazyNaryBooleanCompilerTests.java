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

import io.sapl.api.model.Unbound;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.PureOperator;
import io.sapl.api.model.StreamOperator;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationSubscription;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import java.util.stream.Stream;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;

import static io.sapl.api.model.Value.of;
import static io.sapl.util.SaplTesting.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Tests for N-ary lazy boolean operator compilation: Conjunction (&&) and
 * Disjunction (||).
 * <p>
 * Verifies:
 * <ul>
 * <li>Short-circuit semantics (AND: false terminates, OR: true terminates)</li>
 * <li>Cost-stratified evaluation (Values, Pures, Streams)</li>
 * <li>Compile-time folding of Value operands</li>
 * <li>Pures evaluated before stream subscription</li>
 * <li>Lazy stream subscription with switchMap chains</li>
 * <li>Error propagation</li>
 * </ul>
 */
@DisplayName("LazyNaryBooleanCompiler")
class LazyNaryBooleanCompilerTests {

    @Nested
    @DisplayName("conjunction")
    class ConjunctionTests {

        @ParameterizedTest(name = "{0} = {1}")
        @DisplayName("when all values then fold at compile time")
        @CsvSource({ "true && true && true,   true", "true && true && false,  false", "true && false && true,  false",
                "true && false && false, false", "false && true && true,  false", "false && true && false, false",
                "false && false && true, false", "false && false && false, false", })
        void whenAllValuesThenFoldAtCompileTime(String expr, boolean expected) {
            val compiled = compileExpression(expr);
            assertThat(compiled).isInstanceOf(Value.class).isEqualTo(expected ? Value.TRUE : Value.FALSE);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("compiles to the expected value")
        @MethodSource("whenCompiledThenFoldsToExpectedValueCases")
        void whenCompiledThenFoldsToExpectedValue(String description, String source, Value expected) {
            assertCompilesTo(source, expected);
        }

        static Stream<Arguments> whenCompiledThenFoldsToExpectedValueCases() {
            return Stream.of(
                    arguments("when four operands then correct result", "true && true && true && true", Value.TRUE),
                    arguments("when five operands with false then short circuits",
                            "true && false && true && true && true", Value.FALSE));
        }

        @Test
        @DisplayName("when value with subscription element then returns pure operator")
        void whenValueWithSubscriptionElementThenReturnsPureOperator() {
            val compiled = compileExpression("true && subject && true");
            assertThat(compiled).isInstanceOf(PureOperator.class);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("evaluates to the expected value")
        @MethodSource("whenEvaluatedThenYieldsExpectedValueCases")
        void whenEvaluatedThenYieldsExpectedValue(String description, String source, Map<String, Value> variables,
                Value expected) {
            assertEvaluatesTo(source, variables, expected);
        }

        static Stream<Arguments> whenEvaluatedThenYieldsExpectedValueCases() {
            return Stream.of(
                    arguments("when value with variable and all true then evaluates to true", "true && flag && true",
                            Map.of("flag", Value.TRUE), Value.TRUE),
                    arguments("when value with variable and one false then evaluates to false", "true && flag && true",
                            Map.of("flag", Value.FALSE), Value.FALSE),
                    arguments("when multiple variables all true then evaluates to true", "a && b && c",
                            Map.of("a", Value.TRUE, "b", Value.TRUE, "c", Value.TRUE), Value.TRUE),
                    arguments("when multiple variables one false then evaluates to false", "a && b && c",
                            Map.of("a", Value.TRUE, "b", Value.FALSE, "c", Value.TRUE), Value.FALSE));
        }

        @Test
        @DisplayName("when value false then compile time short circuit")
        void whenValueFalseThenCompileTimeShortCircuit() {
            // false && anything should be FALSE at compile time
            assertCompilesTo("false && true && true", Value.FALSE);
        }

        @Test
        @DisplayName("when type mismatch dominated by false then folds to false")
        void whenTypeMismatchDominatedByFalseThenFoldsToFalse() {
            // Kleene: a FALSE operand folds the conjunction to FALSE despite a type
            // mismatch elsewhere.
            assertCompilesTo("true && 5 && false", Value.FALSE);
        }

        @Test
        @DisplayName("when type mismatch in variable then error")
        void whenTypeMismatchInVariableThenError() {
            assertEvaluatesToError("true && notBoolean && true", Map.of("notBoolean", of("hello")));
        }

        @Test
        @DisplayName("when error in values then compile time error")
        void whenErrorInValuesThenCompileTimeError() {
            val compiled = compileExpression("true && undefined && true");
            assertThat(compiled).isInstanceOf(ErrorValue.class);
        }
    }

    @Nested
    @DisplayName("disjunction")
    class DisjunctionTests {

        @ParameterizedTest(name = "{0} = {1}")
        @DisplayName("when all values then fold at compile time")
        @CsvSource({ "true || true || true,   true", "true || true || false,  true", "true || false || true,  true",
                "true || false || false, true", "false || true || true,  true", "false || true || false, true",
                "false || false || true, true", "false || false || false, false", })
        void whenAllValuesThenFoldAtCompileTime(String expr, boolean expected) {
            val compiled = compileExpression(expr);
            assertThat(compiled).isInstanceOf(Value.class).isEqualTo(expected ? Value.TRUE : Value.FALSE);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("compiles to the expected value")
        @MethodSource("whenCompiledThenFoldsToExpectedValueCases")
        void whenCompiledThenFoldsToExpectedValue(String description, String source, Value expected) {
            assertCompilesTo(source, expected);
        }

        static Stream<Arguments> whenCompiledThenFoldsToExpectedValueCases() {
            return Stream.of(
                    arguments("when four operands then correct result", "false || false || false || false",
                            Value.FALSE),
                    arguments("when five operands with true then short circuits",
                            "false || true || false || false || false", Value.TRUE));
        }

        @Test
        @DisplayName("when value with subscription element then returns pure operator")
        void whenValueWithSubscriptionElementThenReturnsPureOperator() {
            val compiled = compileExpression("false || subject || false");
            assertThat(compiled).isInstanceOf(PureOperator.class);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("evaluates to the expected value")
        @MethodSource("whenEvaluatedThenYieldsExpectedValueCases")
        void whenEvaluatedThenYieldsExpectedValue(String description, String source, Map<String, Value> variables,
                Value expected) {
            assertEvaluatesTo(source, variables, expected);
        }

        static Stream<Arguments> whenEvaluatedThenYieldsExpectedValueCases() {
            return Stream.of(
                    arguments("when value with variable and all false then evaluates to false",
                            "false || flag || false", Map.of("flag", Value.FALSE), Value.FALSE),
                    arguments("when value with variable and one true then evaluates to true", "false || flag || false",
                            Map.of("flag", Value.TRUE), Value.TRUE),
                    arguments("when multiple variables all false then evaluates to false", "a || b || c",
                            Map.of("a", Value.FALSE, "b", Value.FALSE, "c", Value.FALSE), Value.FALSE),
                    arguments("when multiple variables one true then evaluates to true", "a || b || c",
                            Map.of("a", Value.FALSE, "b", Value.TRUE, "c", Value.FALSE), Value.TRUE));
        }

        @Test
        @DisplayName("when value true then compile time short circuit")
        void whenValueTrueThenCompileTimeShortCircuit() {
            // true || anything should be TRUE at compile time
            assertCompilesTo("true || false || false", Value.TRUE);
        }

        @Test
        @DisplayName("when type mismatch dominated by true then folds to true")
        void whenTypeMismatchDominatedByTrueThenFoldsToTrue() {
            // Kleene: a TRUE operand folds the disjunction to TRUE despite a type mismatch
            // elsewhere.
            assertCompilesTo("false || \"string\" || true", Value.TRUE);
        }

        @Test
        @DisplayName("when type mismatch in variable then error")
        void whenTypeMismatchInVariableThenError() {
            assertEvaluatesToError("false || notBoolean || false", Map.of("notBoolean", of(123)));
        }

        @Test
        @DisplayName("when error in values then compile time error")
        void whenErrorInValuesThenCompileTimeError() {
            val compiled = compileExpression("false || undefined || false");
            assertThat(compiled).isInstanceOf(ErrorValue.class);
        }
    }

    @Nested
    @DisplayName("strata")
    class StrataTests {

        @ParameterizedTest(name = "{0}")
        @DisplayName("when all values then returns value")
        @CsvSource({ "conjunction,true && true && true", "disjunction,false || false || false" })
        void whenAllValuesThenReturnsValue(String description, String expr) {
            val compiled = compileExpression(expr);
            assertThat(compiled).isInstanceOf(Value.class);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("when values and subscription element then returns pure operator")
        @CsvSource({ "conjunction,true && subject && true", "disjunction,false || subject || false" })
        void whenValuesAndSubscriptionElementThenReturnsPureOperator(String description, String expr) {
            val compiled = compileExpression(expr);
            assertThat(compiled).isInstanceOf(PureOperator.class);
        }

        @Test
        @DisplayName("when only subscription elements then returns pure operator")
        void whenOnlySubscriptionElementsThenReturnsPureOperator() {
            val compiled = compileExpression("subject && action && resource");
            assertThat(compiled).isInstanceOf(PureOperator.class);
        }

        @Test
        @DisplayName("when has stream then returns stream operator")
        void whenHasStreamThenReturnsStreamOperator() {
            val compiled = compileExpression("true && <test.attr> && true");
            assertThat(compiled).isInstanceOf(StreamOperator.class);
        }

        @Test
        @DisplayName("when short circuit value no other strata then immediate result")
        void whenShortCircuitValueNoOtherStrataThenImmediateResult() {
            // false && ... for Conjunction should return false immediately
            assertCompilesTo("false && true && true", Value.FALSE);
        }

        @Test
        @DisplayName("when identity values then folded away")
        void whenIdentityValuesThenFoldedAway() {
            // true && true && subject should fold away the trues, leaving just subject
            val compiled = compileExpression("true && true && subject");
            assertThat(compiled).isInstanceOf(PureOperator.class);
            // The PureOperator should just evaluate subject
        }
    }

    @Nested
    @DisplayName("short circuit")
    class ShortCircuitTests {

        @Test
        @DisplayName("conjunction short circuits on first false")
        void conjunctionShortCircuitsOnFirstFalse() {
            // If first pure returns false, second should not be evaluated
            // We can verify this indirectly by checking compile-time behavior
            assertCompilesTo("false && undefined && true", Value.FALSE);
        }

        @Test
        @DisplayName("disjunction short circuits on first true")
        void disjunctionShortCircuitsOnFirstTrue() {
            // If first pure returns true, second should not be evaluated
            assertCompilesTo("true || undefined || false", Value.TRUE);
        }

        @Test
        @DisplayName("conjunction evaluates left to right pure")
        void conjunctionEvaluatesLeftToRightPure() {
            // First pure is false, second would cause errors but shouldn't be reached
            val ctx    = testContext(Map.of("a", Value.FALSE, "b", Value.error("should not see this")));
            val result = evaluateExpression("a && b && true", ctx);
            assertThat(result).isEqualTo(Value.FALSE);
        }

        @Test
        @DisplayName("disjunction evaluates left to right pure")
        void disjunctionEvaluatesLeftToRightPure() {
            // First pure is true, second would cause errors but shouldn't be reached
            val ctx    = testContext(Map.of("a", Value.TRUE, "b", Value.error("should not see this")));
            val result = evaluateExpression("a || b || false", ctx);
            assertThat(result).isEqualTo(Value.TRUE);
        }
    }

    @Nested
    @DisplayName("depends on subscription")
    class DependsOnSubscriptionTests {

        @Test
        @DisplayName("when subscription element then result depends on subscription")
        void whenSubscriptionElementThenResultDependsOnSubscription() {
            // Subscription elements depend on subscription
            val compiled = compileExpression("true && subject && true");
            assertThat(compiled).isInstanceOf(PureOperator.class)
                    .extracting(c -> ((PureOperator) c).isDependingOnSubscription()).isEqualTo(true);
        }

        @Test
        @DisplayName("when multiple subscription elements then result depends")
        void whenMultipleSubscriptionElementsThenResultDepends() {
            val compiled = compileExpression("subject && action && resource");
            assertThat(compiled).isInstanceOf(PureOperator.class)
                    .extracting(c -> ((PureOperator) c).isDependingOnSubscription()).isEqualTo(true);
        }
    }

    @Nested
    @DisplayName("stream operator")
    class StreamOperatorTests {

        // Conjunction with streams

        @Test
        @DisplayName("conjunction values and stream then returns stream operator")
        void conjunctionValuesAndStreamThenReturnsStreamOperator() {
            val compiled = compileExpression("true && <test.attr> && true");
            assertThat(compiled).isInstanceOf(StreamOperator.class);
        }

        @Test
        @DisplayName("conjunction stream emits true then result is true")
        void conjunctionStreamEmitsTrueThenResultIsTrue() {
            val value = evaluate("true && <test.attr> && true").with("test.attr", Value.TRUE).value();
            assertThat(value).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("conjunction stream emits false then short circuits")
        void conjunctionStreamEmitsFalseThenShortCircuits() {
            val value = evaluate("true && <test.attr> && true").with("test.attr", Value.FALSE).value();
            assertThat(value).isEqualTo(Value.FALSE);
        }

        @Test
        @DisplayName("conjunction left false short circuits right not discovered")
        void conjunctionLeftFalseShortCircuitsRightNotDiscovered() {
            // a.attr=FALSE makes the lazy AND short-circuit at the left. The right
            // operand <b.attr> is never inspected, so its subscription is never
            // requested. Verifies the lazy non-subscription property explicitly,
            // which was previously hidden inside Reactor switchMap chains.
            val evaluation = evaluate("<a.attr> && <b.attr>").with("a.attr", Value.FALSE).result();

            assertThat(evaluation).satisfies(e -> assertThat(e.result()).isEqualTo(Value.FALSE),
                    e -> assertThat(e.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactly("a.attr"));
        }

        @Test
        @DisplayName("conjunction left true right discovered on demand")
        void conjunctionLeftTrueRightDiscoveredOnDemand() {
            // a.attr=TRUE forces the lazy AND to evaluate the right operand. The
            // right side <b.attr> is discovered as a new subscription this round.
            // Result is null because b.attr was unknown when this round's snapshot
            // was bound. The attribute dependency set proves the right subscription request.
            val evaluation = evaluate("<a.attr> && <b.attr>").with("a.attr", Value.TRUE).result();

            assertThat(evaluation).satisfies(e -> assertThat(e.result()).isEqualTo(Unbound.INSTANCE),
                    e -> assertThat(e.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactlyInAnyOrder("a.attr", "b.attr"));
        }

        // Disjunction with streams

        @Test
        @DisplayName("disjunction values and stream then returns stream operator")
        void disjunctionValuesAndStreamThenReturnsStreamOperator() {
            val compiled = compileExpression("false || <test.attr> || false");
            assertThat(compiled).isInstanceOf(StreamOperator.class);
        }

        @Test
        @DisplayName("disjunction stream emits false then result is false")
        void disjunctionStreamEmitsFalseThenResultIsFalse() {
            val value = evaluate("false || <test.attr> || false").with("test.attr", Value.FALSE).value();
            assertThat(value).isEqualTo(Value.FALSE);
        }

        @Test
        @DisplayName("disjunction stream emits true then short circuits")
        void disjunctionStreamEmitsTrueThenShortCircuits() {
            val value = evaluate("false || <test.attr> || false").with("test.attr", Value.TRUE).value();
            assertThat(value).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("disjunction left true short circuits right not discovered")
        void disjunctionLeftTrueShortCircuitsRightNotDiscovered() {
            // a.attr=TRUE makes the lazy OR short-circuit at the left. The right
            // operand <b.attr> is never inspected, so its subscription is never
            // requested.
            val evaluation = evaluate("<a.attr> || <b.attr>").with("a.attr", Value.TRUE).result();

            assertThat(evaluation).satisfies(e -> assertThat(e.result()).isEqualTo(Value.TRUE),
                    e -> assertThat(e.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactly("a.attr"));
        }

        @Test
        @DisplayName("disjunction left false right discovered on demand")
        void disjunctionLeftFalseRightDiscoveredOnDemand() {
            // a.attr=FALSE forces the lazy OR to evaluate the right operand. The
            // right side <b.attr> is discovered as a new subscription this round.
            // Result is null because b.attr was unknown when this round's snapshot
            // was bound. The attribute dependency set proves the right subscription request.
            val evaluation = evaluate("<a.attr> || <b.attr>").with("a.attr", Value.FALSE).result();

            assertThat(evaluation).satisfies(e -> assertThat(e.result()).isEqualTo(Unbound.INSTANCE),
                    e -> assertThat(e.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactlyInAnyOrder("a.attr", "b.attr"));
        }

        // Error handling in streams

        @Test
        @DisplayName("conjunction stream emits error then propagates error")
        void conjunctionStreamEmitsErrorThenPropagatesError() {
            val value = evaluate("true && <test.attr> && true").with("test.attr", Value.error("Stream errors")).value();
            assertThat(value).isInstanceOf(ErrorValue.class).extracting(v -> ((ErrorValue) v).message()).asString()
                    .contains("Stream errors");
        }

        @Test
        @DisplayName("disjunction stream emits error then propagates error")
        void disjunctionStreamEmitsErrorThenPropagatesError() {
            val value = evaluate("false || <test.attr> || false").with("test.attr", Value.error("Stream errors"))
                    .value();
            assertThat(value).isInstanceOf(ErrorValue.class).extracting(v -> ((ErrorValue) v).message()).asString()
                    .contains("Stream errors");
        }

        @Test
        @DisplayName("conjunction stream type mismatch then returns error")
        void conjunctionStreamTypeMismatchThenReturnsError() {
            val value = evaluate("true && <test.attr> && true").with("test.attr", of("not a boolean")).value();
            assertThat(value).isInstanceOf(ErrorValue.class);
        }

        // Pure short-circuit before stream subscription (using subscription elements
        // for runtime resolution)

        @Test
        @DisplayName("conjunction pure short circuits no stream subscription")
        void conjunctionPureShortCircuitsNoStreamSubscription() {
            // Since subject is FALSE, the stream is never read.
            val value = evaluate("subject && <test.attr>")
                    .withSubscription(AuthorizationSubscription.of(Value.FALSE, Value.NULL, Value.NULL, Value.NULL))
                    .with("test.attr", Value.TRUE).value();
            assertThat(value).isEqualTo(Value.FALSE);
        }

        @Test
        @DisplayName("disjunction pure short circuits no stream subscription")
        void disjunctionPureShortCircuitsNoStreamSubscription() {
            // Since subject is TRUE, the stream is never read.
            val value = evaluate("subject || <test.attr>")
                    .withSubscription(AuthorizationSubscription.of(Value.TRUE, Value.NULL, Value.NULL, Value.NULL))
                    .with("test.attr", Value.FALSE).value();
            assertThat(value).isEqualTo(Value.TRUE);
        }

        // Pures + Streams combined (using subscription elements for runtime resolution)

        @Test
        @DisplayName("conjunction pures and streams all pass then true")
        void conjunctionPuresAndStreamsAllPassThenTrue() {
            val value = evaluate("subject && <test.attr>")
                    .withSubscription(AuthorizationSubscription.of(Value.TRUE, Value.NULL, Value.NULL, Value.NULL))
                    .with("test.attr", Value.TRUE).value();
            assertThat(value).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("disjunction pures and streams all fail then false")
        void disjunctionPuresAndStreamsAllFailThenFalse() {
            val value = evaluate("subject || <test.attr>")
                    .withSubscription(AuthorizationSubscription.of(Value.FALSE, Value.NULL, Value.NULL, Value.NULL))
                    .with("test.attr", Value.FALSE).value();
            assertThat(value).isEqualTo(Value.FALSE);
        }
    }

    @Nested
    @DisplayName("multi event stream")
    class MultiEventStreamTests {

        @Test
        @DisplayName("conjunction single stream multiple emissions tracks all changes")
        void conjunctionSingleStreamMultipleEmissionsTracksAllChanges() {
            // Each rebinding of test.attr is one round. The value flows through
            // the bare attribute access immediately.
            val driver = evaluate("<test.attr>");
            driver.step(); // discovery

            for (val v : List.of(Value.TRUE, Value.TRUE, Value.FALSE, Value.TRUE)) {
                driver.with("test.attr", v);
                assertThat(driver.step().result()).isEqualTo(v);
            }
        }

        @Test
        @DisplayName("conjunction stream transitions to false output reflects change")
        void conjunctionStreamTransitionsToFalseOutputReflectsChange() {
            // true && <stream>: pure constant on left is folded. Only the stream
            // attribute is in the dep set. Each round reflects the new value.
            val driver = evaluate("true && <test.attr>");
            driver.step();

            for (val v : List.of(Value.TRUE, Value.FALSE, Value.TRUE)) {
                driver.with("test.attr", v);
                assertThat(driver.step().result()).isEqualTo(v);
            }
        }

        @Test
        @DisplayName("disjunction stream transitions to true output reflects change")
        void disjunctionStreamTransitionsToTrueOutputReflectsChange() {
            // false || <stream>: same shape, OR with constant false on left.
            val driver = evaluate("false || <test.attr>");
            driver.step();

            for (val v : List.of(Value.FALSE, Value.TRUE, Value.FALSE)) {
                driver.with("test.attr", v);
                assertThat(driver.step().result()).isEqualTo(v);
            }
        }

        @Test
        @DisplayName("conjunction two streams first changes re evaluates second")
        void conjunctionTwoStreamsFirstChangesReEvaluatesSecond() {
            // Drives <a.attr> && <b.attr> through five rounds, asserting on the
            // attribute dependency set after each step to verify the lazy AND's behaviour
            // directly:
            // * lazy discovery : b only enters the dep set once a resolves to TRUE
            // * lazy short-circuit : when a flips back to FALSE, b leaves the dep set
            // * lazy re-subscribe : when a returns to TRUE, b re-enters
            // Each round's attribute dependencies reflect exactly the subscriptions the expression
            // touched that round. Pre-snapshot, this property was not directly
            // observable. It was hidden in switchMap chains.
            val driver = evaluate("<a.attr> && <b.attr>");

            // Round 1: empty snapshot. Lazy AND only requests left.
            val r1 = driver.step();
            assertThat(r1).satisfies(r -> assertThat(r.result()).isEqualTo(Unbound.INSTANCE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactly("a.attr"));

            // Round 2: bind a=TRUE. Lazy AND now needs the right side. B is discovered.
            driver.with("a.attr", Value.TRUE);
            val r2 = driver.step();
            assertThat(r2).satisfies(r -> assertThat(r.result()).isEqualTo(Unbound.INSTANCE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactlyInAnyOrder("a.attr", "b.attr"));

            // Round 3: bind b=TRUE. Both resolved. Lazy AND walks both sides.
            driver.with("b.attr", Value.TRUE);
            val r3 = driver.step();
            assertThat(r3).satisfies(r -> assertThat(r.result()).isEqualTo(Value.TRUE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactlyInAnyOrder("a.attr", "b.attr"));

            // Round 4: flip a to FALSE. Lazy short-circuits at left. B drops from attribute dependencies.
            driver.with("a.attr", Value.FALSE);
            val r4 = driver.step();
            assertThat(r4).satisfies(r -> assertThat(r.result()).isEqualTo(Value.FALSE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactly("a.attr"));

            // Round 5: a returns to TRUE. b re-subscribes. Its prior binding still applies.
            driver.with("a.attr", Value.TRUE);
            val r5 = driver.step();
            assertThat(r5).satisfies(r -> assertThat(r.result()).isEqualTo(Value.TRUE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactlyInAnyOrder("a.attr", "b.attr"));
        }

        @Test
        @DisplayName("disjunction two streams first changes re evaluates second")
        void disjunctionTwoStreamsFirstChangesReEvaluatesSecond() {
            // Mirror of the conjunction equivalent above, but with || and inverted
            // truth values. Drives <a> || <b> with a: FALSE -> TRUE -> FALSE,
            // b held at FALSE. Verifies lazy short-circuit (a=TRUE drops b) and
            // re-subscribe (a=FALSE again brings b back).
            val driver = evaluate("<a.attr> || <b.attr>");

            driver.step(); // discovery: only a

            driver.with("a.attr", Value.FALSE);
            val r2 = driver.step();
            assertThat(r2).satisfies(r -> assertThat(r.result()).isEqualTo(Unbound.INSTANCE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactlyInAnyOrder("a.attr", "b.attr"));

            driver.with("b.attr", Value.FALSE);
            assertThat(driver.step().result()).isEqualTo(Value.FALSE);

            driver.with("a.attr", Value.TRUE);
            val r4 = driver.step();
            assertThat(r4).satisfies(r -> assertThat(r.result()).isEqualTo(Value.TRUE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactly("a.attr"));

            driver.with("a.attr", Value.FALSE);
            val r5 = driver.step();
            assertThat(r5).satisfies(r -> assertThat(r.result()).isEqualTo(Value.FALSE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactlyInAnyOrder("a.attr", "b.attr"));
        }

        @Test
        @DisplayName("conjunction three streams all true all in dependencies")
        void conjunctionThreeStreamsAllTrueAllInDependencies() {
            // <a> && <b> && <c> with all TRUE: every step adds the next stream
            // to the dep set lazily, eventually all three contribute.
            val driver = evaluate("<a.attr> && <b.attr> && <c.attr>");

            driver.step(); // discovery: a only

            driver.with("a.attr", Value.TRUE);
            assertThat(driver.step().attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                    .containsExactlyInAnyOrder("a.attr", "b.attr");

            driver.with("b.attr", Value.TRUE);
            assertThat(driver.step().attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                    .containsExactlyInAnyOrder("a.attr", "b.attr", "c.attr");

            driver.with("c.attr", Value.TRUE);
            val r4 = driver.step();
            assertThat(r4).satisfies(r -> assertThat(r.result()).isEqualTo(Value.TRUE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactlyInAnyOrder("a.attr", "b.attr", "c.attr"));
        }

        @Test
        @DisplayName("conjunction three streams middle is false short circuits third never discovered")
        void conjunctionThreeStreamsMiddleIsFalseShortCircuitsThirdNeverDiscovered() {
            // <a> && <b> && <c> with a=TRUE, b=FALSE: short-circuits at b. C
            // never enters the dep set.
            val driver = evaluate("<a.attr> && <b.attr> && <c.attr>");

            driver.step();

            driver.with("a.attr", Value.TRUE);
            driver.step();

            driver.with("b.attr", Value.FALSE);
            val r3 = driver.step();
            assertThat(r3).satisfies(r -> assertThat(r.result()).isEqualTo(Value.FALSE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactlyInAnyOrder("a.attr", "b.attr"));
        }

        @Test
        @DisplayName("disjunction three streams middle is true short circuits third never discovered")
        void disjunctionThreeStreamsMiddleIsTrueShortCircuitsThirdNeverDiscovered() {
            // <a> || <b> || <c> with a=FALSE, b=TRUE: short-circuits at b. C
            // never enters the dep set.
            val driver = evaluate("<a.attr> || <b.attr> || <c.attr>");

            driver.step();

            driver.with("a.attr", Value.FALSE);
            driver.step();

            driver.with("b.attr", Value.TRUE);
            val r3 = driver.step();
            assertThat(r3).satisfies(r -> assertThat(r.result()).isEqualTo(Value.TRUE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactlyInAnyOrder("a.attr", "b.attr"));
        }

        @Test
        @DisplayName("bar attribute error propagates per round")
        void barAttributeErrorPropagatesPerRound() {
            // <test.attr> rebound each round. An error binding propagates as the
            // round's value just like a normal value would.
            val driver = evaluate("<test.attr>");
            driver.step();

            driver.with("test.attr", Value.TRUE);
            assertThat(driver.step().result()).isEqualTo(Value.TRUE);

            driver.with("test.attr", Value.error("mid-stream failure"));
            val rErr = driver.step();
            assertThat(rErr.result()).isInstanceOf(ErrorValue.class).extracting(v -> ((ErrorValue) v).message())
                    .asString().contains("mid-stream failure");

            driver.with("test.attr", Value.TRUE);
            assertThat(driver.step().result()).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("conjunction type mismatch mid stream propagates error per round")
        void conjunctionTypeMismatchMidStreamPropagatesErrorPerRound() {
            // true && <test.attr>: when <test.attr> is bound to a non-boolean
            // value, the type-check inside the lazy AND fails for that round
            // and recovers when a boolean value is rebound.
            val driver = evaluate("true && <test.attr>");
            driver.step();

            driver.with("test.attr", Value.TRUE);
            assertThat(driver.step().result()).isEqualTo(Value.TRUE);

            driver.with("test.attr", of("not boolean"));
            val rErr = driver.step();
            assertThat(rErr.result()).isInstanceOf(ErrorValue.class);

            driver.with("test.attr", Value.TRUE);
            assertThat(driver.step().result()).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("conjunction alternating true false produces alternating output")
        void conjunctionAlternatingTrueFalseProducesAlternatingOutput() {
            // <stream> && true: each round echoes the bound stream value.
            val driver = evaluate("<test.attr> && true");
            driver.step();

            for (val v : List.of(Value.TRUE, Value.FALSE, Value.TRUE, Value.FALSE, Value.TRUE)) {
                driver.with("test.attr", v);
                assertThat(driver.step().result()).isEqualTo(v);
            }
        }

        @Test
        @DisplayName("disjunction alternating false true produces alternating output")
        void disjunctionAlternatingFalseTrueProducesAlternatingOutput() {
            // <stream> || false: each round echoes the bound stream value.
            val driver = evaluate("<test.attr> || false");
            driver.step();

            for (val v : List.of(Value.FALSE, Value.TRUE, Value.FALSE, Value.TRUE, Value.FALSE)) {
                driver.with("test.attr", v);
                assertThat(driver.step().result()).isEqualTo(v);
            }
        }

        @Test
        @DisplayName("conjunction pure and stream pure evaluated once per stream emission")
        void conjunctionPureAndStreamPureEvaluatedOncePerStreamEmission() {
            // subject && <test.attr> with subject=TRUE. The pure left is
            // evaluated each round, the stream right is rebound per round.
            val driver = evaluate("subject && <test.attr>")
                    .withSubscription(AuthorizationSubscription.of(Value.TRUE, Value.NULL, Value.NULL, Value.NULL));
            driver.step();

            for (val v : List.of(Value.TRUE, Value.TRUE, Value.FALSE)) {
                driver.with("test.attr", v);
                assertThat(driver.step().result()).isEqualTo(v);
            }
        }

        @Test
        @DisplayName("conjunction long sequence all true produces true each round")
        void conjunctionLongSequenceAllTrueProducesTrueEachRound() {
            // Drives true && <test.attr> through 10 rounds with TRUE. Each
            // round emits TRUE.
            val driver = evaluate("true && <test.attr>");
            driver.step();

            for (int i = 0; i < 10; i++) {
                driver.with("test.attr", Value.TRUE);
                assertThat(driver.step().result()).isEqualTo(Value.TRUE);
            }
        }

        @Test
        @DisplayName("conjunction two streams both emit multiple combines correctly")
        void conjunctionTwoStreamsBothEmitMultipleCombinesCorrectly() {
            // <a> && <b> where a flips TRUE, TRUE, FALSE. B held at TRUE.
            // First two rounds full-eval to TRUE. Third round short-circuits
            // (b drops from attribute dependencies).
            val driver = evaluate("<a.attr> && <b.attr>");
            driver.step();

            driver.with("a.attr", Value.TRUE);
            driver.step();

            driver.with("b.attr", Value.TRUE);
            assertThat(driver.step().result()).isEqualTo(Value.TRUE);

            // a still TRUE. B still TRUE. Attribute dependencies still both
            assertThat(driver.step().result()).isEqualTo(Value.TRUE);

            driver.with("a.attr", Value.FALSE);
            val r5 = driver.step();
            assertThat(r5).satisfies(r -> assertThat(r.result()).isEqualTo(Value.FALSE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactly("a.attr"));
        }

        @Test
        @DisplayName("disjunction two streams first false then true second not in deps after short circuit")
        void disjunctionTwoStreamsFirstFalseThenTrueSecondNotInDepsAfterShortCircuit() {
            // <a> || <b>: a=FALSE, b=FALSE. Both in attribute dependencies and resolve to FALSE.
            // Then a=TRUE. Lazy OR short-circuits and b drops from attribute dependencies.
            val driver = evaluate("<a.attr> || <b.attr>");
            driver.step();

            driver.with("a.attr", Value.FALSE);
            driver.step();

            driver.with("b.attr", Value.FALSE);
            val r3 = driver.step();
            assertThat(r3).satisfies(r -> assertThat(r.result()).isEqualTo(Value.FALSE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactlyInAnyOrder("a.attr", "b.attr"));

            driver.with("a.attr", Value.TRUE);
            val r4 = driver.step();
            assertThat(r4).satisfies(r -> assertThat(r.result()).isEqualTo(Value.TRUE),
                    r -> assertThat(r.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactly("a.attr"));
        }
    }

    @Nested
    @DisplayName("error propagation")
    class ErrorPropagationTests {

        @ParameterizedTest(name = "{0}")
        @DisplayName("error in pure propagates")
        @CsvSource({ "conjunction,true && broken && true", "disjunction,false || broken || false" })
        void errorInPurePropagates(String description, String expr) {
            val ctx    = testContext(Map.of("broken", Value.error("broken variable")));
            val result = evaluateExpression(expr, ctx);
            assertThat(result).isInstanceOf(ErrorValue.class).extracting(v -> ((ErrorValue) v).message()).asString()
                    .contains("broken");
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("error after short circuit not reached")
        @CsvSource({ "conjunction,false,a && b,false", "disjunction,true,a || b,true" })
        void errorAfterShortCircuitNotReached(String description, boolean shortCircuitValue, String expr,
                boolean expected) {
            // Should short-circuit before reaching the errors
            val a      = shortCircuitValue ? Value.TRUE : Value.FALSE;
            val ctx    = testContext(Map.of("a", a, "b", Value.error("should not see")));
            val result = evaluateExpression(expr, ctx);
            assertThat(result).isEqualTo(expected ? Value.TRUE : Value.FALSE);
        }
    }

}
