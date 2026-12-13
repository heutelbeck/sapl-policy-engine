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

import static io.sapl.api.shared.NameValidator.MAX_NAME_LENGTH;
import static io.sapl.util.SaplTesting.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionBroker;
import io.sapl.api.functions.FunctionInvocation;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.*;
import io.sapl.ast.Expression;
import io.sapl.functions.DefaultFunctionBroker;
import io.sapl.functions.libraries.ReflectionFunctionLibrary;
import io.sapl.functions.libraries.StandardFunctionLibrary;

import lombok.val;

@DisplayName("FunctionCallCompiler")
class FunctionCallCompilerTests {

    @Test
    @DisplayName("when function call with all literal args then constant folds at compile time")
    void whenFunctionCallWithAllLiteralArgsThenConstantFoldsAtCompileTime() {
        val broker = functionBroker("test.fn", args -> Value.of(args.size()));
        val ctx    = compilationContext(broker);
        val result = compileExpression("test.fn(1, 2, 3)", ctx);

        // Should be constant folded to a Value at compile time
        assertThat(result).isInstanceOf(Value.class).isEqualTo(Value.of(3));
    }

    @Test
    @DisplayName("when function call with no args then constant folds")
    void whenFunctionCallWithNoArgsThenConstantFolds() {
        val broker = functionBroker("test.fn", args -> Value.of("no-args"));
        val ctx    = compilationContext(broker);
        val result = compileExpression("test.fn()", ctx);

        assertThat(result).isInstanceOf(Value.class).isEqualTo(Value.of("no-args"));
    }

    @Test
    @DisplayName("when function call with literal args then passes arguments correctly")
    void whenFunctionCallWithLiteralArgsThenPassesArgumentsCorrectly() {
        val captured = new FunctionInvocation[1];
        val broker   = capturingFunctionBroker(captured, Value.of("ok"));
        val ctx      = compilationContext(broker);
        compileExpression("test.fn(\"hello\", 42, true)", ctx);

        assertThat(captured[0]).isNotNull().satisfies(invocation -> {
            assertThat(invocation.functionName().full()).isEqualTo("test.fn");
            assertThat(invocation.arguments()).containsExactly(Value.of("hello"), Value.of(42), Value.TRUE);
        });
    }

    @Test
    @DisplayName("when function call with pure arg then returns pure operator")
    void whenFunctionCallWithPureArgThenReturnsPureOperator() {
        val broker = functionBroker("test.fn", args -> args.getFirst());
        val ctx    = testContext(broker, Map.of("x", Value.of(100)));
        val result = evaluateExpression("test.fn(x)", ctx);

        // Expression depends on variable, should be PureOperator evaluated at runtime
        assertThat(result).isEqualTo(Value.of(100));
    }

    @Test
    @DisplayName("when function call with mixed value and pure then returns pure operator")
    void whenFunctionCallWithMixedValueAndPureThenReturnsPureOperator() {
        val captured = new ArrayList<FunctionInvocation>();
        val broker   = capturingFunctionBroker(captured, args -> Value.of("result"));
        val ctx      = testContext(broker, Map.of("x", Value.of("dynamic")));
        val result   = evaluateExpression("test.fn(\"static\", x, 42)", ctx);

        assertThat(result).isEqualTo(Value.of("result"));
        assertThat(captured).hasSize(1).first().extracting(FunctionInvocation::arguments)
                .isEqualTo(List.of(Value.of("static"), Value.of("dynamic"), Value.of(42)));
    }

    @Test
    @DisplayName("when function call with pure arg and error from pure then propagates error")
    void whenFunctionCallWithPureArgAndErrorFromPureThenPropagatesError() {
        val broker = functionBroker("test.fn", args -> Value.of("should not reach"));
        val ctx    = testContext(broker, Map.of("x", Value.error("pure errors")));
        val result = evaluateExpression("test.fn(x)", ctx);

        assertThat(result).isInstanceOf(ErrorValue.class).extracting(v -> ((ErrorValue) v).message()).asString()
                .contains("pure errors");
    }

    @Test
    @DisplayName("when function call returns error then propagates error")
    void whenFunctionCallReturnsErrorThenPropagatesError() {
        val broker = functionBroker("test.fn", args -> Value.error("function errors"));
        val ctx    = testContext(broker, Map.of());
        val result = evaluateExpression("test.fn()", ctx);

        assertThat(result).isInstanceOf(ErrorValue.class).extracting(v -> ((ErrorValue) v).message()).asString()
                .contains("function errors");
    }

    @Test
    @DisplayName("when function call with stream arg then computes per stream value across rounds")
    void whenFunctionCallWithStreamArgThenComputesPerStreamValueAcrossRounds() {
        // Drives test.fn(<stream.attr>) where the function multiplies its arg by 10.
        // Each round binds a new value for stream.attr. The function is invoked
        // synchronously and the new value flows out per round.
        val fnBroker = functionBroker("test.fn",
                args -> Value.of(((NumberValue) args.getFirst()).value().intValue() * 10));
        val driver   = evaluate("test.fn(<stream.attr>)").withFunctionBroker(fnBroker);

        // Round 1: discovery only.
        driver.step();

        driver.with("stream.attr", Value.of(1));
        assertThat(driver.step().result()).isEqualTo(Value.of(10));

        driver.with("stream.attr", Value.of(2));
        assertThat(driver.step().result()).isEqualTo(Value.of(20));

        driver.with("stream.attr", Value.of(3));
        assertThat(driver.step().result()).isEqualTo(Value.of(30));
    }

    @Test
    @DisplayName("when function call with mixed static and stream args then stream value flows into arguments")
    void whenFunctionCallWithMixedStaticAndStreamArgsThenStreamValueFlowsIntoArguments() {
        // Drives test.fn("prefix", <num.attr>, "suffix"). A captured-args function
        // broker records each invocation. Verifies that as num.attr's bound value
        // changes, the function receives the new arg list each round.
        val captured = new ArrayList<FunctionInvocation>();
        val fnBroker = capturingFunctionBroker(captured, args -> Value.of("ok"));
        val driver   = evaluate("test.fn(\"prefix\", <num.attr>, \"suffix\")").withFunctionBroker(fnBroker);

        // Round 1: discovery only.
        driver.step();

        driver.with("num.attr", Value.of(5));
        driver.step();
        assertThat(captured.getLast().arguments()).containsExactly(Value.of("prefix"), Value.of(5), Value.of("suffix"));

        driver.with("num.attr", Value.of(10));
        driver.step();
        assertThat(captured.getLast().arguments()).containsExactly(Value.of("prefix"), Value.of(10),
                Value.of("suffix"));
    }

    @Test
    @DisplayName("when function call with stream arg error then propagates error")
    void whenFunctionCallWithStreamArgErrorThenPropagatesError() {
        val fnBroker = functionBroker("test.fn", args -> Value.of("should not reach"));
        val value    = evaluate("test.fn(<err.attr>)").withFunctionBroker(fnBroker)
                .with("err.attr", Value.error("stream errors")).value();

        assertThat(value).isInstanceOf(ErrorValue.class).extracting(v -> ((ErrorValue) v).message()).asString()
                .contains("stream errors");
    }

    @Test
    @DisplayName("when function call with multiple stream args then combines latest")
    void whenFunctionCallWithMultipleStreamArgsThenCombinesLatest() {
        val fnBroker = functionBroker("test.fn", args -> {
                         val a = ((TextValue) args.get(0)).value();
                         val b = ((TextValue) args.get(1)).value();
                         return Value.of(a + "-" + b);
                     });
        val value    = evaluate("test.fn(<a.attr>, <b.attr>)").withFunctionBroker(fnBroker)
                .with("a.attr", Value.of("A1")).with("b.attr", Value.of("B1")).value();

        assertThat(value).isEqualTo(Value.of("A1-B1"));
    }

    @Test
    @DisplayName("when function call with multiple streams and one error then propagates error")
    void whenFunctionCallWithMultipleStreamsAndOneErrorThenPropagatesError() {
        val fnBroker = functionBroker("test.fn", args -> Value.of("should not reach"));
        val value    = evaluate("test.fn(<ok.attr>, <err.attr>)").withFunctionBroker(fnBroker)
                .with("ok.attr", Value.of("ok")).with("err.attr", Value.error("bad stream")).value();

        assertThat(value).isInstanceOf(ErrorValue.class).extracting(v -> ((ErrorValue) v).message()).asString()
                .contains("bad stream");
    }

    @Test
    @DisplayName("when function call with undefined arg then passes all args through")
    void whenFunctionCallWithUndefinedArgThenPassesAllArgsThrough() {
        val captured = new ArrayList<FunctionInvocation>();
        val broker   = capturingFunctionBroker(captured, args -> Value.of(args.size()));
        val ctx      = testContext(broker, Map.of("x", Value.UNDEFINED));
        val result   = evaluateExpression("test.fn(1, x, 3)", ctx);

        // Compiler no longer drops undefined args. Function library is
        // responsible for handling undefined inputs (matching attribute
        // PIP behavior).
        assertThat(result).isEqualTo(Value.of(3));
        assertThat(captured).hasSize(1).first().extracting(FunctionInvocation::arguments)
                .isEqualTo(List.of(Value.of(1), Value.UNDEFINED, Value.of(3)));
    }

    @Test
    @DisplayName("when all pure function with subscription arg then depends on subscription")
    void whenAllPureFunctionWithSubscriptionArgThenDependsOnSubscription() {
        val broker = functionBroker("test.fn", args -> Value.of("ok"));
        val ctx    = compilationContext(broker);
        val result = compileExpression("test.fn(subject)", ctx);

        // Subscription element reference means depends on subscription
        assertThat(result).isInstanceOf(PureOperator.class)
                .extracting(r -> ((PureOperator) r).isDependingOnSubscription()).isEqualTo(true);
    }

    @Test
    @DisplayName("when no args function then not depending on subscription")
    void whenNoArgsFunctionThenNotDependingOnSubscription() {
        // No-args function with broker gets constant-folded to a Value, so we need
        // to test without a broker to get a NoArgsFunction. But that returns
        // ErrorValue.
        // So we test AllPureFunction with only literal args indirectly via the constant
        // folding.
        val broker = functionBroker("test.fn", args -> Value.of("result"));
        val ctx    = compilationContext(broker);
        val result = compileExpression("test.fn()", ctx);

        // Constant folded to Value at compile time
        assertThat(result).isInstanceOf(Value.class).isEqualTo(Value.of("result"));
    }

    @Test
    @DisplayName("when function call with multiple streams then merges all dependencies")
    void whenFunctionCallWithMultipleStreamsThenMergesAllDependencies() {
        val fnBroker = functionBroker("test.fn", args -> Value.of("result"));
        val eval     = evaluate("test.fn(<a.attr>, <b.attr>)").withFunctionBroker(fnBroker)
                .with("a.attr", Value.of("A")).with("b.attr", Value.of("B"));

        assertThat(eval).satisfies(e -> assertThat(e.value()).isEqualTo(Value.of("result")),
                e -> assertThat(e.invocations()).extracting(invocation -> invocation.attributeName().full())
                        .containsExactlyInAnyOrder("a.attr", "b.attr"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "test_lib.fn", "test.fn_name", "lib$.fn", "_lib.$fn2" })
    @DisplayName("Lexer-valid function names compile and evaluate with a dynamic argument")
    void whenFunctionNameMatchesLexerThenEvaluationInvokesBroker(String functionName) {
        val broker = functionBroker(functionName, List::getFirst);
        val ctx    = testContext(broker, Map.of("x", Value.of("result")));

        assertThat(evaluateExpression(functionName + "(x)", ctx)).isEqualTo(Value.of("result"));
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("Invalid function names fail at compile time before evaluation")
    @MethodSource("invalidFunctionNames")
    void whenFunctionNameIsSyntacticallyInvalidThenCompilerExceptionIsRaisedBeforeEvaluation(String invalidName) {
        val                    ctx       = compilationContext();
        val                    arguments = List.<Expression>of();
        final ThrowingCallable compile   = () -> FunctionCallCompiler.compile(invalidName, arguments, TEST_LOCATION,
                ctx);

        assertThatThrownBy(compile).isInstanceOf(SaplCompilerException.class)
                .hasMessage(FunctionCallCompiler.ERROR_INVALID_FUNCTION_NAME.formatted(invalidName));
    }

    static Stream<String> invalidFunctionNames() {
        return Stream.of("bad-name.fn", "lib.bad-name", "1lib.fn", "lib.1fn", "lib..fn", "a.b.c",
                "lib." + "a".repeat(MAX_NAME_LENGTH));
    }

    @Test
    @DisplayName("when function call with single stream then preserves dependency")
    void whenFunctionCallWithSingleStreamThenPreservesDependency() {
        val fnBroker = functionBroker("test.fn", args -> Value.of("result"));
        val eval     = evaluate("test.fn(<test.attr>)").withFunctionBroker(fnBroker).with("test.attr",
                Value.of("value"));

        assertThat(eval).satisfies(e -> assertThat(e.value()).isEqualTo(Value.of("result")),
                e -> assertThat(e.onlyInvocation().attributeName().full()).isEqualTo("test.attr"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "test.fn()", "test.fn(1)", "test.fn(x)" })
    @DisplayName("An error returned by a function carries the location of its call")
    void whenFunctionReturnsErrorWithoutLocationThenTheCallLocationIsSet(String call) {
        val shared = Value.error("function errors");
        val broker = functionBroker("test.fn", args -> shared);
        val ctx    = testContext(broker, Map.of("x", Value.of(100)));

        val atStart = evaluateExpression(call, ctx);
        val shifted = evaluateExpression("    " + call, ctx);

        assertThat(shared.location()).isNull();
        assertThat(atStart).isInstanceOfSatisfying(ErrorValue.class,
                first -> assertThat(shifted).isInstanceOfSatisfying(ErrorValue.class, second -> {
                    assertThat(first.location()).isNotNull();
                    assertThat(second).satisfies(s -> assertThat(s.location()).isNotNull(),
                            s -> assertThat(s.location().start()).isEqualTo(first.location().start() + 4));
                    assertThat(first.message()).isEqualTo(shared.message());
                }));
    }

    @Test
    @DisplayName("An error returned by a function over a stream argument carries the location of its call")
    void whenStreamFunctionReturnsErrorWithoutLocationThenTheCallLocationIsSet() {
        val fnBroker = functionBroker("test.fn", args -> Value.error("function errors"));
        val driver   = evaluate("test.fn(<stream.attr>)").withFunctionBroker(fnBroker);

        driver.step();
        driver.with("stream.attr", Value.of(1));

        assertThat(driver.step().result()).isInstanceOfSatisfying(ErrorValue.class,
                error -> assertThat(error.location()).isNotNull());
    }

    @Test
    @DisplayName("An error that already has a location keeps it")
    void whenFunctionReturnsErrorWithLocationThenTheLocationIsKept() {
        val origin  = evaluateExpression("test.fn(x)", testContext(
                functionBroker("test.fn", args -> Value.error("function errors")), Map.of("x", Value.TRUE)));
        val located = (ErrorValue) origin;
        val broker  = functionBroker("test.fn", args -> located);

        assertThat(evaluateExpression("        test.fn(x)", testContext(broker, Map.of("x", Value.TRUE))))
                .isInstanceOfSatisfying(ErrorValue.class,
                        error -> assertThat(error.location()).isEqualTo(located.location()));
    }

    @Test
    @DisplayName("when an argument fails while an attribute argument has no value yet then the call has no value yet")
    void whenAnArgumentFailsWhileAnAttributeHasNoValueYetThenTheCallHasNoValueYet() {
        val call = "filter.replace(subject / 0, <test.attr>)";

        assertThat(evaluate(call)).satisfies(evaluation -> assertThat(evaluation.value()).isInstanceOf(Unbound.class),
                evaluation -> assertThat(evaluation.with("test.attr", Value.of(1)).value())
                        .isInstanceOf(ErrorValue.class));
    }

    @Nested
    @DisplayName("Calls that resolve to no function")
    class CallsThatResolveToNoFunction {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("when a call resolves to no loaded function then the expression is refused at the call")
        void whenACallResolvesToNoLoadedFunctionThenTheExpressionIsRefusedAtTheCall(String expression,
                String functionName, int argumentCount, int start, int end) {
            final ThrowingCallable compile = () -> compileExpression(expression);

            assertThatThrownBy(compile).isInstanceOfSatisfying(SaplCompilerException.class,
                    refusal -> assertThat(refusal)
                            .hasMessage(FunctionCallCompiler.ERROR_NO_FUNCTION_FOR_CALL
                                    .formatted(functionName, argumentCount))
                            .extracting(SaplCompilerException::getLocation)
                            .satisfies(location -> assertThat(location).isNotNull()
                                    .extracting(SourceLocation::start, SourceLocation::end)
                                    .containsExactly(start, end)));
        }

        static Stream<Arguments> whenACallResolvesToNoLoadedFunctionThenTheExpressionIsRefusedAtTheCall() {
            return Stream.of(arguments("unknown.function()", "unknown.function", 0, 0, 18),
                    arguments("unknown.function(1)", "unknown.function", 1, 0, 19),
                    arguments("unknown.function(subject)", "unknown.function", 1, 0, 25),
                    arguments("unknown.function(<test.attr>)", "unknown.function", 1, 0, 29),
                    arguments("unknown.function(1 / 0)", "unknown.function", 1, 0, 23),
                    arguments("standard.length()", "standard.length", 0, 0, 17),
                    arguments("standard.length(1, 2)", "standard.length", 2, 0, 21),
                    arguments("1 + unknown.function(1)", "unknown.function", 1, 4, 23),
                    arguments("false && unknown.function()", "unknown.function", 0, 9, 27),
                    arguments("1 / 0 + unknown.function()", "unknown.function", 0, 8, 26),
                    arguments("1 / 0 == unknown.function()", "unknown.function", 0, 9, 27),
                    arguments("(1 / 0) ^ unknown.function()", "unknown.function", 0, 10, 28),
                    arguments("(1 / 0) in unknown.function()", "unknown.function", 0, 11, 29),
                    arguments("(1 / 0) in [unknown.function()]", "unknown.function", 0, 12, 30),
                    arguments("filter.replace(1 / 0, unknown.function())", "unknown.function", 0, 22, 40),
                    arguments("[1 / 0, unknown.function()]", "unknown.function", 0, 8, 26),
                    arguments("{\"a\": 1 / 0, \"b\": unknown.function()}", "unknown.function", 0, 18, 36),
                    arguments("<test.attr(1 / 0, unknown.function())>", "unknown.function", 0, 18, 36),
                    arguments("(1 / 0).<test.attr(unknown.function())>", "unknown.function", 0, 19, 37),
                    arguments("(1 / 0) |- { @.a : unknown.function }", "unknown.function", 1, 13, 35),
                    arguments("(1 / 0) |- { @[(unknown.function())] : filter.remove }", "unknown.function", 0, 16, 34),
                    arguments("[1] |- { @[(unknown.function())] : filter.replace(1 / 0) }", "unknown.function", 0, 12,
                            30),
                    arguments("[1] |- { @[0] : filter.replace(1 / 0), @[0] : unknown.function }", "unknown.function", 1,
                            39, 62),
                    arguments("(1 / 0) |- each unknown.function", "unknown.function", 1, 0, 32),
                    arguments("undefined |- each unknown.function", "unknown.function", 1, 0, 34),
                    arguments("undefined |- { @.a : unknown.function }", "unknown.function", 1, 15, 37),
                    arguments("[][(unknown.function())]", "unknown.function", 0, 4, 22),
                    arguments("(1 / 0).a[?(unknown.function())]", "unknown.function", 0, 12, 30),
                    arguments("(1 / 0) |- unknown.function", "unknown.function", 1, 0, 27),
                    arguments("1 / 0 :: unknown.function()", "unknown.function", 0, 9, 27),
                    arguments("subject |- unknown.function", "unknown.function", 1, 0, 27),
                    arguments("subject |- each unknown.function(2)", "unknown.function", 2, 0, 35),
                    arguments("subject |- { @.a : unknown.function(2) }", "unknown.function", 2, 13, 38));
        }
    }

    @Nested
    @DisplayName("Calls for the policy index")
    class CallsForThePolicyIndex {

        @ParameterizedTest(name = "{0}")
        @DisplayName("the same call written at two places is one operand for the policy index")
        @ValueSource(strings = { "simple.length(subject)", "simple.addValue(subject.n, 1)",
                "simple.length(simple.append(subject, \"a\"))", "simple.length(subject) == 3" })
        void whenTwoCallsComputeTheSameThenTheyAreSemanticallyEqual(String source) {
            val first  = (PureOperator) compileExpression(source);
            val second = (PureOperator) compileExpression("  " + source);
            assertThat(first).satisfies(f -> assertThat(f.semanticEquals(second)).isTrue(),
                    f -> assertThat(second.semanticEquals(f)).isTrue(),
                    f -> assertThat(f.semanticHash()).isEqualTo(second.semanticHash()));
        }

        @ParameterizedTest(name = "{0} and {1}")
        @DisplayName("calls that do not compute the same are distinct operands")
        @CsvSource(delimiter = '|', textBlock = """
                simple.length(subject)        | simple.doubleValue(subject)
                simple.length(subject)        | simple.length(action)
                simple.addValue(subject, 1)   | simple.addValue(subject, 2)
                simple.addValue(subject, 1)   | simple.addValue(1, subject)
                simple.append(subject)        | simple.append(subject, subject)
                simple.length(subject)        | [subject]
                """)
        void whenTwoCallsDoNotComputeTheSameThenTheyAreNotSemanticallyEqual(String firstSource, String secondSource) {
            val first  = (PureOperator) compileExpression(firstSource);
            val second = (PureOperator) compileExpression(secondSource);
            assertThat(first).satisfies(f -> assertThat(f.semanticEquals(second)).isFalse(),
                    f -> assertThat(second.semanticEquals(f)).isFalse());
        }
    }

    @Nested
    @DisplayName("Errors as arguments")
    class ErrorsAsArguments {

        private static final String     ATTRIBUTE       = "failing.attribute";
        private static final ErrorValue ATTRIBUTE_ERROR = Value.error("The attribute failed.");
        private static final Value      SUBJECT         = Value.ofObject(Map.of("n", Value.of(1)));

        private static FunctionBroker libraries() {
            val broker = new DefaultFunctionBroker();
            broker.load(new StandardFunctionLibrary());
            broker.load(new ReflectionFunctionLibrary());
            broker.load(new ProbeLibrary());
            return broker;
        }

        private static StreamResult evaluateWithLibraries(String expression) {
            return evaluate(expression).withFunctionBroker(libraries()).withSubject(SUBJECT)
                    .with(ATTRIBUTE, ATTRIBUTE_ERROR).value();
        }

        static Stream<Arguments> callsOfFunctionsAcceptingErrors() {
            return Stream.of(arguments("standard.onErrorMap(1/0, 999)", Value.of(999)),
                    arguments("standard.onErrorMap(subject.n / 0, 999)", Value.of(999)),
                    arguments("standard.onErrorMap(<failing.attribute>, 999)", Value.of(999)),
                    arguments("standard.onErrorMap(subject.n, 1/0)", Value.of(1)),
                    arguments("reflect.isError(1/0)", Value.TRUE),
                    arguments("reflect.isError(subject.n / 0)", Value.TRUE),
                    arguments("reflect.isError(<failing.attribute>)", Value.TRUE),
                    arguments("reflect.isError(subject.n)", Value.FALSE),
                    arguments("reflect.isDefined(1/0)", Value.FALSE),
                    arguments("reflect.isDefined(subject.n / 0)", Value.FALSE),
                    arguments("reflect.isDefined(<failing.attribute>)", Value.FALSE),
                    arguments("reflect.typeOf(1/0)", Value.of("ERROR")),
                    arguments("reflect.typeOf(subject.n / 0)", Value.of("ERROR")),
                    arguments("reflect.typeOf(<failing.attribute>)", Value.of("ERROR")),
                    arguments("reflect.typeOf(subject.n)", Value.of("NUMBER")),
                    arguments("probe.countErrors(1/0, subject.n / 0, <failing.attribute>, 4)", Value.of(3)));
        }

        @ParameterizedTest(name = "{0} is {1}")
        @MethodSource("callsOfFunctionsAcceptingErrors")
        @DisplayName("A function that accepts errors receives the error and its result is the result of the call")
        void whenFunctionAcceptsErrorsThenItReceivesTheErrorArgument(String expression, Value expected) {
            assertThat(evaluateWithLibraries(expression)).isEqualTo(expected);
        }

        @Test
        @DisplayName("A constant error in an argument of a function that accepts errors is folded at compile time")
        void whenFunctionAcceptsErrorsAndAllArgumentsAreConstantThenTheCallIsFolded() {
            assertThat(compileExpression("standard.onErrorMap(1/0, 999)", libraries())).isEqualTo(Value.of(999));
        }

        @Test
        @DisplayName("An error in the fallback is the result when the guarded value is an error too")
        void whenGuardedValueAndFallbackAreErrorsThenTheErrorOfTheFallbackIsReturned() {
            assertThat(evaluateWithLibraries("standard.onErrorMap(1/0, <failing.attribute>)")).isInstanceOfSatisfying(
                    ErrorValue.class, error -> assertThat(error.message()).isEqualTo(ATTRIBUTE_ERROR.message()));
        }

        static Stream<Arguments> callsOfFunctionsNotAcceptingErrors() {
            return Stream.of(arguments("probe.called(1/0)", "1/0"), arguments("probe.called(1, 1/0, 2/0)", "1/0"),
                    arguments("probe.called(subject.n / 0)", "subject.n / 0"),
                    arguments("probe.called(1, subject.n / 0, 2/0)", "subject.n / 0"),
                    arguments("probe.called(<failing.attribute>)", "<failing.attribute>"),
                    arguments("probe.called(1, <failing.attribute>, subject.n / 0)", "<failing.attribute>"));
        }

        @MethodSource("callsOfFunctionsNotAcceptingErrors")
        @ParameterizedTest(name = "{0} is the error of {1}")
        @DisplayName("A function that does not accept errors is not called and the first error argument is the result")
        void whenFunctionDoesNotAcceptErrorsThenTheFirstErrorArgumentIsTheResult(String expression,
                String erroringArgument) {
            val expected = evaluateWithLibraries(erroringArgument);

            assertThat(evaluateWithLibraries(expression)).isInstanceOfSatisfying(ErrorValue.class,
                    error -> assertThat(expected).isInstanceOfSatisfying(ErrorValue.class,
                            argumentError -> assertThat(error.message()).isEqualTo(argumentError.message())));
        }

        @Test
        @DisplayName("A constant error for a function that does not accept errors is the compiled call and keeps its location")
        void whenFunctionDoesNotAcceptErrorsThenTheConstantErrorIsTheCompiledExpression() {
            val broker     = libraries();
            val expression = "probe.called(1/0)";

            assertThat(compileExpression(expression, broker)).isInstanceOfSatisfying(ErrorValue.class,
                    error -> assertThat(compileExpression("1/0", broker)).isInstanceOfSatisfying(ErrorValue.class,
                            argumentError -> {
                                assertThat(error.message()).isEqualTo(argumentError.message());
                                assertThat(error.location().start())
                                        .isEqualTo(argumentError.location().start() + expression.indexOf("1/0"));
                            }));
        }

        @FunctionLibrary(name = "probe")
        public static class ProbeLibrary {

            @Function
            public static Value called(Value... arguments) {
                return Value.of("called");
            }

            @Function(acceptsErrors = true)
            public static Value countErrors(Value... arguments) {
                return Value.of(Stream.of(arguments).filter(ErrorValue.class::isInstance).count());
            }
        }
    }

}
