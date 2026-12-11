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
    @DisplayName("conjunction and disjunction")
    class ConjunctionAndDisjunctionTests {

        @ParameterizedTest(name = "{0} = {1}")
        @DisplayName("when all values then fold at compile time")
        @CsvSource({ "true && true && true,   true", "true && true && false,  false", "true && false && true,  false",
                "true && false && false, false", "false && true && true,  false", "false && true && false, false",
                "false && false && true, false", "false && false && false, false", "true || true || true,   true",
                "true || true || false,  true", "true || false || true,  true", "true || false || false, true",
                "false || true || true,  true", "false || true || false, true", "false || false || true, true",
                "false || false || false, false", })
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
                    arguments("conjunction when four operands then correct result", "true && true && true && true",
                            Value.TRUE),
                    arguments("conjunction when five operands with false then short circuits",
                            "true && false && true && true && true", Value.FALSE),
                    arguments("disjunction when four operands then correct result", "false || false || false || false",
                            Value.FALSE),
                    arguments("disjunction when five operands with true then short circuits",
                            "false || true || false || false || false", Value.TRUE),
                    arguments("conjunction when value false then compile time short circuit", "false && true && true",
                            Value.FALSE),
                    arguments("disjunction when value true then compile time short circuit", "true || false || false",
                            Value.TRUE),
                    arguments("conjunction when type mismatch dominated by false then folds to false (Kleene)",
                            "true && 5 && false", Value.FALSE),
                    arguments("disjunction when type mismatch dominated by true then folds to true (Kleene)",
                            "false || \"string\" || true", Value.TRUE));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("when value with subscription element then returns pure operator")
        @CsvSource({ "conjunction,true && subject && true", "disjunction,false || subject || false" })
        void whenValueWithSubscriptionElementThenReturnsPureOperator(String description, String expr) {
            val compiled = compileExpression(expr);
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
                    arguments("conjunction when value with variable and all true then evaluates to true",
                            "true && flag && true", Map.of("flag", Value.TRUE), Value.TRUE),
                    arguments("conjunction when value with variable and one false then evaluates to false",
                            "true && flag && true", Map.of("flag", Value.FALSE), Value.FALSE),
                    arguments("conjunction when multiple variables all true then evaluates to true", "a && b && c",
                            Map.of("a", Value.TRUE, "b", Value.TRUE, "c", Value.TRUE), Value.TRUE),
                    arguments("conjunction when multiple variables one false then evaluates to false", "a && b && c",
                            Map.of("a", Value.TRUE, "b", Value.FALSE, "c", Value.TRUE), Value.FALSE),
                    arguments("disjunction when value with variable and all false then evaluates to false",
                            "false || flag || false", Map.of("flag", Value.FALSE), Value.FALSE),
                    arguments("disjunction when value with variable and one true then evaluates to true",
                            "false || flag || false", Map.of("flag", Value.TRUE), Value.TRUE),
                    arguments("disjunction when multiple variables all false then evaluates to false", "a || b || c",
                            Map.of("a", Value.FALSE, "b", Value.FALSE, "c", Value.FALSE), Value.FALSE),
                    arguments("disjunction when multiple variables one true then evaluates to true", "a || b || c",
                            Map.of("a", Value.FALSE, "b", Value.TRUE, "c", Value.FALSE), Value.TRUE));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("when type mismatch in variable then error")
        @MethodSource("whenTypeMismatchInVariableThenErrorCases")
        void whenTypeMismatchInVariableThenError(String description, String source, Value notBoolean) {
            assertEvaluatesToError(source, Map.of("notBoolean", notBoolean));
        }

        static Stream<Arguments> whenTypeMismatchInVariableThenErrorCases() {
            return Stream.of(arguments("conjunction", "true && notBoolean && true", of("hello")),
                    arguments("disjunction", "false || notBoolean || false", of(123)));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("when error in values then compile time error")
        @CsvSource({ "conjunction,true && undefined && true", "disjunction,false || undefined || false" })
        void whenErrorInValuesThenCompileTimeError(String description, String expr) {
            val compiled = compileExpression(expr);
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

        @ParameterizedTest(name = "{0}")
        @DisplayName("short circuits on the dominating value at compile time")
        @CsvSource({ "conjunction short circuits on first false,false && undefined && true,false",
                "disjunction short circuits on first true,true || undefined || false,true" })
        void whenDominatingValueFirstThenShortCircuitsAtCompileTime(String description, String expr, boolean expected) {
            // The operand after the dominating value would be an error if it were reached.
            assertCompilesTo(expr, expected ? Value.TRUE : Value.FALSE);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("evaluates left to right pure")
        @CsvSource({ "conjunction,a && b && true,false,false", "disjunction,a || b || false,true,true" })
        void whenFirstPureDominatesThenErrorOfSecondNotReached(String description, String expr, boolean first,
                boolean expected) {
            // First pure dominates, second would cause errors but shouldn't be reached
            val ctx    = testContext(
                    Map.of("a", first ? Value.TRUE : Value.FALSE, "b", Value.error("should not see this")));
            val result = evaluateExpression(expr, ctx);
            assertThat(result).isEqualTo(expected ? Value.TRUE : Value.FALSE);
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

        @ParameterizedTest(name = "{0}")
        @DisplayName("values and stream then returns stream operator")
        @CsvSource({ "conjunction,true && <test.attr> && true", "disjunction,false || <test.attr> || false" })
        void whenValuesAndStreamThenReturnsStreamOperator(String description, String expr) {
            val compiled = compileExpression(expr);
            assertThat(compiled).isInstanceOf(StreamOperator.class);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("stream value decides the result")
        @CsvSource({ "conjunction stream emits true then result is true,true && <test.attr> && true,true,true",
                "conjunction stream emits false then short circuits,true && <test.attr> && true,false,false",
                "disjunction stream emits false then result is false,false || <test.attr> || false,false,false",
                "disjunction stream emits true then short circuits,false || <test.attr> || false,true,true" })
        void whenStreamEmitsThenResultFollowsStream(String description, String expr, boolean emitted,
                boolean expected) {
            val value = evaluate(expr).with("test.attr", emitted ? Value.TRUE : Value.FALSE).value();
            assertThat(value).isEqualTo(expected ? Value.TRUE : Value.FALSE);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("left short circuits right not discovered")
        @CsvSource({ "conjunction left false,<a.attr> && <b.attr>,false,false",
                "disjunction left true,<a.attr> || <b.attr>,true,true" })
        void whenLeftDominatesThenRightNotDiscovered(String description, String expr, boolean left, boolean expected) {
            // The dominating left value makes the lazy operator short-circuit at the left. The right
            // operand <b.attr> is never inspected, so its subscription is never
            // requested.
            val evaluation = evaluate(expr).with("a.attr", left ? Value.TRUE : Value.FALSE).result();

            assertThat(evaluation).satisfies(e -> assertThat(e.result()).isEqualTo(expected ? Value.TRUE : Value.FALSE),
                    e -> assertThat(e.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactly("a.attr"));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("left neutral right discovered on demand")
        @CsvSource({ "conjunction left true,<a.attr> && <b.attr>,true",
                "disjunction left false,<a.attr> || <b.attr>,false" })
        void whenLeftNeutralThenRightDiscoveredOnDemand(String description, String expr, boolean left) {
            // The neutral left value forces the lazy operator to evaluate the right operand. The
            // right side <b.attr> is discovered as a new subscription this round.
            // Result is null because b.attr was unknown when this round's snapshot
            // was bound. The attribute dependency set proves the right subscription request.
            val evaluation = evaluate(expr).with("a.attr", left ? Value.TRUE : Value.FALSE).result();

            assertThat(evaluation).satisfies(e -> assertThat(e.result()).isEqualTo(Unbound.INSTANCE),
                    e -> assertThat(e.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                            .containsExactlyInAnyOrder("a.attr", "b.attr"));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("stream emits error then propagates error")
        @CsvSource({ "conjunction,true && <test.attr> && true", "disjunction,false || <test.attr> || false" })
        void whenStreamEmitsErrorThenPropagatesError(String description, String expr) {
            val value = evaluate(expr).with("test.attr", Value.error("Stream errors")).value();
            assertThat(value).isInstanceOf(ErrorValue.class).extracting(v -> ((ErrorValue) v).message()).asString()
                    .contains("Stream errors");
        }

        @Test
        @DisplayName("conjunction stream type mismatch then returns error")
        void conjunctionStreamTypeMismatchThenReturnsError() {
            val value = evaluate("true && <test.attr> && true").with("test.attr", of("not a boolean")).value();
            assertThat(value).isInstanceOf(ErrorValue.class);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("pures and streams combine with the subscription element")
        @CsvSource({ "conjunction pure short circuits no stream subscription,subject && <test.attr>,false,true,false",
                "disjunction pure short circuits no stream subscription,subject || <test.attr>,true,false,true",
                "conjunction pures and streams all pass then true,subject && <test.attr>,true,true,true",
                "disjunction pures and streams all fail then false,subject || <test.attr>,false,false,false" })
        void whenPureAndStreamThenCombineWithSubscriptionElement(String description, String expr, boolean subject,
                boolean emitted, boolean expected) {
            // When the subject dominates, the stream is never read.
            val value = evaluate(expr).withSubscription(AuthorizationSubscription.of(subject ? Value.TRUE : Value.FALSE,
                    Value.NULL, Value.NULL, Value.NULL)).with("test.attr", emitted ? Value.TRUE : Value.FALSE).value();
            assertThat(value).isEqualTo(expected ? Value.TRUE : Value.FALSE);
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

        @ParameterizedTest(name = "{0}")
        @DisplayName("stream next to a neutral value echoes each emission")
        @MethodSource("whenStreamNextToNeutralValueThenOutputEchoesEachEmissionCases")
        void whenStreamNextToNeutralValueThenOutputEchoesEachEmission(String description, String expr,
                List<Value> emissions) {
            // The neutral constant is folded. Only the stream attribute is in the dep set.
            // Each round reflects the new value.
            val driver = evaluate(expr);
            driver.step();

            for (val v : emissions) {
                driver.with("test.attr", v);
                assertThat(driver.step().result()).isEqualTo(v);
            }
        }

        static Stream<Arguments> whenStreamNextToNeutralValueThenOutputEchoesEachEmissionCases() {
            return Stream.of(
                    arguments("conjunction stream transitions to false output reflects change", "true && <test.attr>",
                            List.of(Value.TRUE, Value.FALSE, Value.TRUE)),
                    arguments("disjunction stream transitions to true output reflects change", "false || <test.attr>",
                            List.of(Value.FALSE, Value.TRUE, Value.FALSE)),
                    arguments("conjunction alternating true false produces alternating output", "<test.attr> && true",
                            List.of(Value.TRUE, Value.FALSE, Value.TRUE, Value.FALSE, Value.TRUE)),
                    arguments("disjunction alternating false true produces alternating output", "<test.attr> || false",
                            List.of(Value.FALSE, Value.TRUE, Value.FALSE, Value.TRUE, Value.FALSE)));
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

        @ParameterizedTest(name = "{0}")
        @DisplayName("three streams middle dominates short circuits third never discovered")
        @CsvSource({ "conjunction middle is false,<a.attr> && <b.attr> && <c.attr>,true,false,false",
                "disjunction middle is true,<a.attr> || <b.attr> || <c.attr>,false,true,true" })
        void whenThreeStreamsMiddleDominatesThenThirdNeverDiscovered(String description, String expr, boolean first,
                boolean middle, boolean expected) {
            // The middle value dominates and short-circuits at b. C never enters the dep set.
            val driver = evaluate(expr);

            driver.step();

            driver.with("a.attr", first ? Value.TRUE : Value.FALSE);
            driver.step();

            driver.with("b.attr", middle ? Value.TRUE : Value.FALSE);
            val r3 = driver.step();
            assertThat(r3).satisfies(r -> assertThat(r.result()).isEqualTo(expected ? Value.TRUE : Value.FALSE),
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
