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
package io.sapl.functions;

import static io.sapl.util.SaplTesting.callFunction;
import static io.sapl.util.SaplTesting.evaluateExpression;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionInvocation;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.functions.FunctionSpecification;
import io.sapl.api.functions.ResolvedFunction;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.shared.FullyQualifiedName;

import lombok.val;

@DisplayName("DefaultFunctionBroker")
class DefaultFunctionBrokerTests {

    private DefaultFunctionBroker broker;

    @BeforeEach
    void setUp() {
        broker = new DefaultFunctionBroker();
    }

    @Test
    void whenLoadWithNullThenThrowsException() {
        assertThatThrownBy(() -> broker.load(null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(DefaultFunctionBroker.ERROR_LIBRARY_INSTANCE_NULL);
    }

    @Test
    void whenLoadLibraryWithoutAnnotationThenThrowsException() {
        class NotAnnotated {
            public Value someMethod() {
                return Value.of("Nyarlathotep");
            }
        }
        val unannotated = new NotAnnotated();

        assertThatThrownBy(() -> broker.load(unannotated)).isInstanceOf(IllegalStateException.class)
                .hasMessage(DefaultFunctionBroker.ERROR_NO_FUNCTION_LIBRARY_ANNOTATION);
    }

    @Test
    void whenLoadLibraryWithBlankNameThenUsesClassName() {
        broker.load(new LibraryWithoutName());

        val invocation = new FunctionInvocation("LibraryWithoutName.invoke", List.of());
        val result     = callFunction(broker, invocation);

        assertThat(result).isNotInstanceOf(ErrorValue.class);
    }

    @Test
    void whenLibraryHasMixedMethodsThenAllRegistered() {
        broker.load(new MixedMethodLibrary());

        val staticInvocation = new FunctionInvocation("nyarlathotep.summonMessenger", List.of());
        val staticResult     = callFunction(broker, staticInvocation);

        assertThat(staticResult).isInstanceOf(TextValue.class).extracting(v -> ((TextValue) v).value())
                .isEqualTo("Nyarlathotep approaches");

        val instanceInvocation = new FunctionInvocation("nyarlathotep.revealForm", List.of());
        val instanceResult     = callFunction(broker, instanceInvocation);

        assertThat(instanceResult).isInstanceOf(TextValue.class).extracting(v -> ((TextValue) v).value())
                .isEqualTo("Haunter of the Dark");

        val transformInvocation = new FunctionInvocation("nyarlathotep.transmute", List.of(Value.of("Faceless God")));
        val transformResult     = callFunction(broker, transformInvocation);

        assertThat(transformResult).isInstanceOf(TextValue.class).extracting(v -> ((TextValue) v).value())
                .isEqualTo("Transformed to Faceless God");
    }

    @Test
    void whenLoadMultipleLibrariesThenAllSuccessful() {
        broker.load(new CthulhuLibrary());
        broker.load(new AzathothLibrary());

        val cthulhuInvocation  = new FunctionInvocation("cthulhu.summonEntity", List.of());
        val azathothInvocation = new FunctionInvocation("azathoth.chaos", List.of());

        assertThat(broker).satisfies(
                actual -> assertThat(callFunction(actual, cthulhuInvocation)).isNotInstanceOf(ErrorValue.class),
                actual -> assertThat(callFunction(actual, azathothInvocation)).isNotInstanceOf(ErrorValue.class));
    }

    @Test
    void whenLoadingDuplicateFunctionSignatureThenThrowsException() {
        broker.load(new CthulhuLibrary());
        val duplicate = new DuplicateCthulhuLibrary();

        assertThatThrownBy(() -> broker.load(duplicate)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(DefaultFunctionBroker.ERROR_FUNCTION_COLLISION.formatted("cthulhu.summonEntity"));
    }

    static Stream<Arguments> librariesWithRefusedFunction() {
        return Stream.of(arguments("dotted library name", new DottedNameLibrary(), "a.b"),
                arguments("dotted library name without functions", new EmptyDottedNameLibrary(), "a.b"),
                arguments("dotted function name", new DottedFunctionNameLibrary(), "partial.nested.refused"),
                arguments("function colliding within the library", new SelfCollidingLibrary(), "partial.f1"),
                arguments("function with an invalid parameter type", new BadSignatureLibrary(), "String"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("librariesWithRefusedFunction")
    @DisplayName("A library with a refused name or function is refused as a whole")
    void whenLibraryHasRefusedNameOrFunctionThenNothingOfItIsRegistered(String description, Object library,
            String offendingName) {
        broker.load(new AzathothLibrary());
        val registeredBefore = List.copyOf(broker.getRegisteredLibraries());

        assertThatThrownBy(() -> broker.load(library))
                .isInstanceOfAny(IllegalArgumentException.class, IllegalStateException.class)
                .hasMessageContaining(offendingName);
        assertThat(broker).satisfies(actual -> assertThat(actual.getRegisteredLibraries()).isEqualTo(registeredBefore),
                actual -> assertThat(actual.resolve(new FullyQualifiedName("partial.f1"), 0)).isEmpty(),
                actual -> assertThat(actual.resolve(new FullyQualifiedName("partial.f2"), 0)).isEmpty(),
                actual -> assertThat(callFunction(actual, new FunctionInvocation("azathoth.chaos", List.of())))
                        .isEqualTo(Value.of("The daemon sultan stirs")));
    }

    @Test
    void whenLoadingOverloadedFunctionsWithDifferentArityThenSucceeds() {
        broker.load(new YogSothothLibrary());

        val noArgsInvocation  = new FunctionInvocation("yog.gate", List.of());
        val oneArgInvocation  = new FunctionInvocation("yog.gate", List.of(Value.of("silver")));
        val twoArgsInvocation = new FunctionInvocation("yog.gate", List.of(Value.of("silver"), Value.of("key")));

        val noArgsResult  = callFunction(broker, noArgsInvocation);
        val oneArgResult  = callFunction(broker, oneArgInvocation);
        val twoArgsResult = callFunction(broker, twoArgsInvocation);

        assertThat(noArgsResult).isInstanceOf(TextValue.class).extracting(v -> ((TextValue) v).value())
                .isEqualTo("no gate");
        assertThat(oneArgResult).isInstanceOf(TextValue.class).extracting(v -> ((TextValue) v).value())
                .isEqualTo("one gate");
        assertThat(twoArgsResult).isInstanceOf(TextValue.class).extracting(v -> ((TextValue) v).value())
                .isEqualTo("two gate");
    }

    @Test
    void whenBestMatchingFunctionThenSelected() {
        broker.load(new ShubNiggurathLibrary());

        val stringInvocation = new FunctionInvocation("shub.transmute", List.of(Value.of("goat")));
        val numberInvocation = new FunctionInvocation("shub.transmute", List.of(Value.of(1000)));

        val stringResult = callFunction(broker, stringInvocation);
        val numberResult = callFunction(broker, numberInvocation);

        assertThat(stringResult).isInstanceOf(TextValue.class).extracting(v -> ((TextValue) v).value())
                .isEqualTo("string transform");
        assertThat(numberResult).isInstanceOf(TextValue.class).extracting(v -> ((TextValue) v).value())
                .isEqualTo("number transform");
    }

    @Test
    void whenFunctionAddedOnceThenEvaluatesConsistently() {
        broker.load(new CthulhuLibrary());

        val invocation = new FunctionInvocation("cthulhu.summonEntity", List.of());
        val result1    = callFunction(broker, invocation);
        val result2    = callFunction(broker, invocation);

        assertThat(result1).isNotInstanceOf(ErrorValue.class).isInstanceOf(TextValue.class)
                .extracting(v -> ((TextValue) v).value()).isEqualTo("Rlyeh rises");
        assertThat(result2).isNotInstanceOf(ErrorValue.class).isInstanceOf(TextValue.class)
                .extracting(v -> ((TextValue) v).value()).isEqualTo("Rlyeh rises");
    }

    @Test
    void whenConcurrentFunctionEvaluationThenThreadSafe() throws Exception {
        broker.load(new CthulhuLibrary());

        val threadCount  = 1000;
        val latch        = new CountDownLatch(threadCount);
        val errors       = Collections.synchronizedList(new ArrayList<Throwable>());
        val successCount = new AtomicInteger(0);

        try (var executor = Executors.newFixedThreadPool(50)) {
            for (var i = 0; i < threadCount; i++) {
                executor.submit(() -> {
                    try {
                        val invocation = new FunctionInvocation("cthulhu.summonEntity", List.of());
                        val result     = callFunction(broker, invocation);

                        if (!(result instanceof ErrorValue)) {
                            successCount.incrementAndGet();
                        } else {
                            errors.add(
                                    new AssertionError("Function returned error: " + ((ErrorValue) result).message()));
                        }
                    } catch (Throwable throwable) {
                        errors.add(throwable);
                    } finally {
                        latch.countDown();
                    }
                });
            }

            Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> latch.getCount() == 0);

            assertThat(errors).isEmpty();
            assertThat(successCount.get()).isEqualTo(threadCount);
        }
    }

    @Test
    void whenConcurrentLibraryLoadingThenThreadSafe() throws Exception {
        val threadCount = 10;
        val latch       = new CountDownLatch(threadCount);
        val errors      = Collections.synchronizedList(new ArrayList<Throwable>());

        try (var executor = Executors.newFixedThreadPool(threadCount)) {
            IntStream.range(0, threadCount).forEach(i -> {
                executor.submit(() -> {
                    try {
                        if (i % 2 == 0) {
                            broker.load(new CthulhuLibrary());
                        } else {
                            broker.load(new AzathothLibrary());
                        }
                    } catch (IllegalArgumentException expectedCollision) {
                        // A library that is already loaded is rejected.
                    } catch (Throwable throwable) {
                        errors.add(throwable);
                    } finally {
                        latch.countDown();
                    }
                });
            });

            Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> latch.getCount() == 0);

            assertThat(errors).isEmpty();
        }
    }

    @Test
    void whenConcurrentLoadAndEvaluateThenThreadSafe() throws Exception {
        broker.load(new CthulhuLibrary());

        val operations = 1000;
        val latch      = new CountDownLatch(operations);
        val errors     = Collections.synchronizedList(new ArrayList<Throwable>());

        try (var executor = Executors.newFixedThreadPool(50)) {
            IntStream.range(0, operations).forEach(i -> {
                executor.submit(() -> {
                    try {
                        if (i % 100 == 0) {
                            broker.load(new AzathothLibrary());
                        } else {
                            val invocation = new FunctionInvocation("cthulhu.summonEntity", List.of());
                            val result     = callFunction(broker, invocation);
                            if (result instanceof ErrorValue error) {
                                errors.add(new AssertionError("Evaluation failed: " + error.message()));
                            }
                        }
                    } catch (IllegalArgumentException expectedCollision) {
                        // A library that is already loaded is rejected.
                    } catch (Throwable throwable) {
                        errors.add(throwable);
                    } finally {
                        latch.countDown();
                    }
                });
            });

            Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> latch.getCount() == 0);

            assertThat(errors).isEmpty();
        }
    }

    @Test
    @DisplayName("concurrent overload loading does not corrupt the spec list read on the eval path")
    void whenConcurrentOverloadLoadAndEvaluateThenNoCorruption() throws Exception {
        val name   = "d7.fn";
        val errors = Collections.synchronizedList(new ArrayList<Throwable>());
        val done   = new AtomicBoolean(false);

        for (int arity = 0; arity < 4; arity++) {
            broker.loadFunction(overload(name, arity));
        }

        try (var executor = Executors.newFixedThreadPool(8)) {
            executor.submit(() -> {
                try {
                    for (int arity = 4; arity < 2000; arity++) {
                        broker.loadFunction(overload(name, arity));
                    }
                } catch (Throwable t) {
                    errors.add(t);
                } finally {
                    done.set(true);
                }
            });
            for (int reader = 0; reader < 6; reader++) {
                executor.submit(() -> {
                    while (!done.get()) {
                        try {
                            // Distinct args miss the cache, so invokeFunction iterates the live list.
                            callFunction(broker,
                                    new FunctionInvocation(name, List.of(Value.of(Long.toString(System.nanoTime())))));
                        } catch (Throwable t) {
                            errors.add(t);
                        }
                    }
                });
            }
        }

        assertThat(errors).isEmpty();
    }

    private static FunctionSpecification named(String result, int parameters, boolean variableArguments) {
        return new FunctionSpecification("overloaded", "fn", Collections.nCopies(parameters, Value.class),
                variableArguments ? Value.class : null, invocation -> Value.of(result));
    }

    static Stream<Arguments> functionsThatACallCouldNotTellApart() {
        return Stream.of(
                arguments("same parameters, one with variable arguments", named("a", 1, false), named("b", 1, true)),
                arguments("same parameters, the one with variable arguments first", named("a", 1, true),
                        named("b", 1, false)),
                arguments("both with variable arguments", named("a", 0, true), named("b", 2, true)));
    }

    @MethodSource("functionsThatACallCouldNotTellApart")
    @ParameterizedTest(name = "{0}")
    @DisplayName("A function that a call could not tell apart from a loaded function of its name is refused")
    void whenACallCouldNotTellTwoFunctionsApartThenTheSecondIsRefused(String description, FunctionSpecification loaded,
            FunctionSpecification refused) {
        broker.loadFunction(loaded);
        final ThrowingCallable load = () -> broker.loadFunction(refused);

        assertThatThrownBy(load).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(DefaultFunctionBroker.ERROR_FUNCTION_COLLISION.formatted("overloaded.fn"));
    }

    static Stream<Arguments> callsOfOverloadedFunctions() {
        return Stream.of(arguments(0, Optional.empty()), arguments(1, Optional.of(Value.of("variable"))),
                arguments(2, Optional.of(Value.of("fixed"))), arguments(3, Optional.of(Value.of("variable"))));
    }

    @MethodSource("callsOfOverloadedFunctions")
    @ParameterizedTest(name = "{0} arguments")
    @DisplayName("A call resolves to the function with exactly its number of parameters before one with variable arguments")
    void whenFunctionsOfOneNameAreToldApartThenACallResolvesToOne(int argumentCount, Optional<Value> expected) {
        broker.loadFunction(named("fixed", 2, false));
        broker.loadFunction(named("variable", 1, true));
        val arguments = Collections.<Value>nCopies(argumentCount, Value.NULL);

        val result = broker.resolve(new FullyQualifiedName("overloaded.fn"), argumentCount)
                .map(function -> function.apply(arguments));

        assertThat(result).isEqualTo(expected);
    }

    private static FunctionSpecification overload(String fullName, int arity) {
        val dot       = fullName.indexOf('.');
        val namespace = fullName.substring(0, dot);
        val fn        = fullName.substring(dot + 1);
        val params    = new ArrayList<Class<? extends Value>>();
        for (int i = 0; i < arity; i++) {
            params.add(TextValue.class);
        }
        return new FunctionSpecification(namespace, fn, params, null, invocation -> Value.UNDEFINED);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("provideInvocationsWithExpectedResults")
    void whenEvaluatingFunctionsThenCorrectResults(String functionName, List<Value> params, String expectedResult) {
        broker.load(new CthulhuLibrary());
        broker.load(new YogSothothLibrary());

        val invocation = new FunctionInvocation(functionName, params);
        val result     = callFunction(broker, invocation);

        assertThat(result).isInstanceOf(TextValue.class).extracting(v -> ((TextValue) v).value())
                .isEqualTo(expectedResult);
    }

    static Stream<Arguments> provideInvocationsWithExpectedResults() {
        return Stream.of(arguments("cthulhu.summonEntity", List.of(), "Rlyeh rises"),
                arguments("cthulhu.awakeDreamer", List.of(Value.of("Hastur")), "Hastur awakens"),
                arguments("yog.gate", List.of(), "no gate"),
                arguments("yog.gate", List.of(Value.of("silver")), "one gate"),
                arguments("yog.gate", List.of(Value.of("silver"), Value.of("key")), "two gate"));
    }

    @ParameterizedTest(name = "{0} with {1} arguments")
    @MethodSource("callsOfNoLoadedFunction")
    @DisplayName("A call of a name that is not loaded or with a number of arguments that no function takes resolves to none")
    void whenNoLoadedFunctionTakesTheCallThenItResolvesToNone(String functionName, int argumentCount) {
        broker.load(new CthulhuLibrary());

        assertThat(broker.resolve(new FullyQualifiedName(functionName), argumentCount)).isEmpty();
    }

    static Stream<Arguments> callsOfNoLoadedFunction() {
        return Stream.of(arguments("nonexistent.function", 0), arguments("cthulhu.summonEntity", 1),
                arguments("cthulhu.awakeDreamer", 0), arguments("wrong.library", 0));
    }

    static Stream<Arguments> librariesWithKeywordNames() {
        return Stream.of(arguments("library named like a keyword", new KeywordNameLibrary()),
                arguments("library named like a keyword without functions", new EmptyKeywordNameLibrary()),
                arguments("function whose method is named like a keyword", new KeywordMethodLibrary()),
                arguments("function whose declared name is a keyword", new KeywordFunctionNameLibrary()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("librariesWithKeywordNames")
    @DisplayName("A library is refused as a whole if its name or the name of a function is a keyword of the language")
    void whenLibraryOrFunctionIsNamedLikeAKeywordThenNothingOfItIsRegistered(String description, Object library) {
        assertThatThrownBy(() -> broker.load(library)).isInstanceOf(IllegalArgumentException.class);
        assertThat(broker).satisfies(actual -> assertThat(actual.getRegisteredLibraries()).isEmpty(),
                actual -> assertThat(actual.resolve(new FullyQualifiedName("keywords.fine"), 0)).isEmpty());
    }

    @FunctionLibrary(name = "all")
    public static class KeywordNameLibrary {

        @Function
        public static Value fine() {
            return Value.TRUE;
        }
    }

    @FunctionLibrary(name = "import")
    public static class EmptyKeywordNameLibrary {
    }

    @FunctionLibrary(name = "keywords")
    public static class KeywordMethodLibrary {

        @Function
        public static Value fine() {
            return Value.TRUE;
        }

        @Function
        public static Value all() {
            return Value.TRUE;
        }
    }

    @Test
    @DisplayName("A name that the grammar accepts without backticks loads and is called as it is written")
    void whenNameIsAReservedIdentifierThenItLoadsAndIsCalledWithoutBackticks() {
        broker.load(new ReservedIdentifierLibrary());

        assertThat(evaluateExpression("priority.first()", broker, Map.of())).isEqualTo(Value.of("first"));
    }

    @FunctionLibrary(name = "priority")
    public static class ReservedIdentifierLibrary {

        @Function
        public static Value first() {
            return Value.of("first");
        }
    }

    @FunctionLibrary(name = "keywords")
    public static class KeywordFunctionNameLibrary {

        @Function
        public static Value fine() {
            return Value.TRUE;
        }

        @Function(name = "in")
        public static Value contained() {
            return Value.TRUE;
        }
    }

    static Stream<Arguments> callsAndWhetherTheyAcceptErrors() {
        return Stream.of(arguments("overload that accepts errors", "inspecting.inspect", 1, true),
                arguments("overload that does not accept errors", "inspecting.inspect", 2, false),
                arguments("variable arguments of a function that accepts errors", "inspecting.inspect", 5, true),
                arguments("fixed arguments only of a function with variable arguments", "inspecting.count", 0, true),
                arguments("function that does not accept errors", "inspecting.plain", 1, false));
    }

    @MethodSource("callsAndWhetherTheyAcceptErrors")
    @ParameterizedTest(name = "{0}: {1} with {2} arguments")
    @DisplayName("The function a call resolves to tells whether it accepts errors")
    void whenCallIsResolvedThenTheResolvedFunctionTellsWhetherItAcceptsErrors(String description, String functionName,
            int argumentCount, boolean expected) {
        broker.load(new ErrorAcceptingLibrary());

        assertThat(broker.resolve(new FullyQualifiedName(functionName), argumentCount))
                .map(ResolvedFunction::acceptsErrors).contains(expected);
    }

    static Stream<Arguments> argumentsWithErrors() {
        val first  = Value.error("The first argument failed.");
        val second = Value.error("The second argument failed.");
        return Stream.of(arguments("an error after a value", List.of(Value.of(1), second), second),
                arguments("two errors", List.of(first, second), first),
                arguments("no error", List.of(Value.of(1), Value.of(2)), Value.FALSE));
    }

    @MethodSource("argumentsWithErrors")
    @ParameterizedTest(name = "{0}")
    @DisplayName("A function that does not accept errors is not applied to an error, and the first error is the result")
    void whenFunctionDoesNotAcceptErrorsThenTheFirstErrorArgumentIsTheResult(String description, List<Value> arguments,
            Value expected) {
        broker.load(new ErrorAcceptingLibrary());

        val result = broker.resolve(new FullyQualifiedName("inspecting.inspect"), 2)
                .map(function -> function.apply(arguments));

        assertThat(result).contains(expected);
    }

    @Test
    @DisplayName("A function that accepts errors is invoked with the error")
    void whenFunctionAcceptsErrorsThenInvocationPassesTheError() {
        broker.load(new ErrorAcceptingLibrary());
        val error = Value.error("The argument failed.");

        assertThat(callFunction(broker, new FunctionInvocation("inspecting.inspect", List.of(error))))
                .isEqualTo(Value.TRUE);
    }

    @FunctionLibrary(name = "inspecting")
    public static class ErrorAcceptingLibrary {

        @Function(acceptsErrors = true)
        public static Value inspect(Value value) {
            return Value.of(value instanceof ErrorValue);
        }

        @Function
        public static Value inspect(Value first, Value second) {
            return Value.FALSE;
        }

        @Function(acceptsErrors = true)
        public static Value inspect(Value first, Value second, Value third, Value... more) {
            return Value.TRUE;
        }

        @Function(acceptsErrors = true)
        public static Value count(Value... values) {
            return Value.of(values.length);
        }

        @Function
        public static Value plain(Value value) {
            return value;
        }
    }

    @FunctionLibrary(name = "cthulhu", description = "Functions for summoning Great Old Ones from Rlyeh")
    public static class CthulhuLibrary {

        @Function(docs = "Summons Cthulhu from the depths of Rlyeh")
        public static Value summonEntity() {
            return Value.of("Rlyeh rises");
        }

        @Function(docs = "Awakens a dreamer in Rlyeh")
        public static Value awakeDreamer(Value name) {
            if (name instanceof TextValue text) {
                return Value.of(text.value() + " awakens");
            }
            return Value.error("Name must be text.");
        }

        @Function(docs = "Summons multiple entities")
        public static Value summonMany(Value... entities) {
            return Value.of(entities.length + " entities summoned");
        }
    }

    @FunctionLibrary(name = "azathoth", description = "Functions invoking the Nuclear Chaos")
    public static class AzathothLibrary {

        @Function(docs = "Invokes the blind idiot god")
        public static Value chaos() {
            return Value.of("The daemon sultan stirs");
        }
    }

    @FunctionLibrary(name = "yog", description = "Functions for opening gates through space and time")
    public static class YogSothothLibrary {

        @Function(docs = "Opens gate with no parameters")
        public static Value gate() {
            return Value.of("no gate");
        }

        @Function(docs = "Opens gate with one key")
        public static Value gate(Value key) {
            return Value.of("one gate");
        }

        @Function(docs = "Opens gate with two keys")
        public static Value gate(Value key1, Value key2) {
            return Value.of("two gate");
        }
    }

    @FunctionLibrary(name = "shub", description = "The Black Goat of the Woods with a Thousand Young")
    public static class ShubNiggurathLibrary {

        @Function(docs = "Transforms string entities")
        public static Value transmute(Value entity) {
            if (entity instanceof TextValue) {
                return Value.of("string transform");
            }
            return Value.of("number transform");
        }
    }

    @FunctionLibrary(name = "cthulhu", description = "Duplicate library for collision testing")
    public static class DuplicateCthulhuLibrary {

        @Function(docs = "Duplicate function for testing collision detection")
        public static Value summonEntity() {
            return Value.of("This should never execute");
        }
    }

    @FunctionLibrary(name = "a.b")
    public static class DottedNameLibrary {

        @Function
        public static Value f1() {
            return Value.TRUE;
        }
    }

    @FunctionLibrary(name = "a.b")
    public static class EmptyDottedNameLibrary {
    }

    @FunctionLibrary(name = "partial")
    public static class DottedFunctionNameLibrary {

        @Function
        public static Value f1() {
            return Value.TRUE;
        }

        @Function
        public static Value f2() {
            return Value.TRUE;
        }

        @Function(name = "nested.refused")
        public static Value refused() {
            return Value.TRUE;
        }
    }

    @FunctionLibrary(name = "partial")
    public static class SelfCollidingLibrary {

        @Function
        public static Value f1() {
            return Value.TRUE;
        }

        @Function
        public static Value f2() {
            return Value.TRUE;
        }

        @Function(name = "f1")
        public static Value secondF1() {
            return Value.FALSE;
        }
    }

    @FunctionLibrary(name = "partial")
    public static class BadSignatureLibrary {

        @Function
        public static Value f1() {
            return Value.TRUE;
        }

        @Function
        public static Value f2() {
            return Value.TRUE;
        }

        @Function
        public static Value refused(String notAValue) {
            return Value.of(notAValue);
        }
    }

    @FunctionLibrary
    public static class LibraryWithoutName {

        @Function
        public static Value invoke() {
            return Value.of("nameless invocation");
        }
    }

    @FunctionLibrary(name = "nyarlathotep", description = "The Crawling Chaos with mixed static and instance methods.")
    public static class MixedMethodLibrary {

        private final String form;

        public MixedMethodLibrary() {
            this.form = "Haunter of the Dark";
        }

        @Function(docs = "Static method that summons the messenger.")
        public static Value summonMessenger() {
            return Value.of("Nyarlathotep approaches");
        }

        @Function(docs = "Instance method that reveals the current form.")
        public Value revealForm() {
            return Value.of(form);
        }

        @Function(docs = "Instance method that transforms with the given name.")
        public Value transmute(Value newForm) {
            if (newForm instanceof TextValue text) {
                return Value.of("Transformed to " + text.value());
            }
            return Value.error("Form must be text.");
        }
    }

}
