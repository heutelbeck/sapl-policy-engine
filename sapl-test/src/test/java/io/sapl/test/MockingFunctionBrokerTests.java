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
package io.sapl.test;

import io.sapl.api.functions.FunctionBroker;
import io.sapl.api.functions.FunctionInvocation;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.test.verification.MockVerificationError;
import io.sapl.test.verification.Times;
import lombok.val;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;

import java.util.List;
import java.util.stream.Stream;

import static io.sapl.test.Matchers.*;
import static io.sapl.test.Matchers.any;
import static io.sapl.test.Matchers.eq;
import static io.sapl.test.verification.Times.*;
import static io.sapl.test.verification.Times.atLeast;
import static io.sapl.test.verification.Times.atMost;
import static io.sapl.test.verification.Times.times;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.*;
import static org.mockito.Mockito.never;

import org.junit.jupiter.api.DisplayName;

@DisplayName("MockingFunctionBroker tests")
class MockingFunctionBrokerTests {

    private static final String FUNCTION_NAME  = "test.function";
    private static final String OTHER_FUNCTION = "other.function";

    private FunctionBroker        delegate;
    private MockingFunctionBroker broker;

    @BeforeEach
    void setUp() {
        delegate = mock(FunctionBroker.class);
        broker   = new MockingFunctionBroker(delegate);
    }

    @Test
    @DisplayName("when mock with single value then always returns that value")
    void whenMockWithSingleValueThenAlwaysReturnsThatValue() {
        val expected = Value.of("mocked");
        broker.mock(FUNCTION_NAME, args(), expected);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(expected);
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(expected);
        verify(delegate, never()).evaluateFunction(ArgumentMatchers.any());
    }

    @ParameterizedTest(name = "delegate answers {0}")
    @ValueSource(booleans = { true, false })
    @DisplayName("Whether a call accepts errors is decided by the delegate, also for a mocked function")
    void whenAskedWhetherCallAcceptsErrorsThenTheDelegateDecides(boolean delegateAnswer) {
        broker.mock(FUNCTION_NAME, args(any()), Value.of("mocked"));
        when(delegate.acceptsErrors(FUNCTION_NAME, 1)).thenReturn(delegateAnswer);

        assertThat(broker.acceptsErrors(FUNCTION_NAME, 1)).isEqualTo(delegateAnswer);
    }

    @Test
    @DisplayName("Without a delegate no call accepts errors")
    void whenNoDelegateThenNoCallAcceptsErrors() {
        val withoutDelegate = new MockingFunctionBroker();
        withoutDelegate.mock(FUNCTION_NAME, args(any()), Value.of("mocked"));

        assertThat(withoutDelegate.acceptsErrors(FUNCTION_NAME, 1)).isFalse();
    }

    @Test
    @DisplayName("when mock zero args then matches zero arg invocation")
    void whenMockZeroArgsThenMatchesZeroArgInvocation() {
        broker.mock(FUNCTION_NAME, args(), Value.of("zero"));

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(Value.of("zero"));
    }

    @Test
    @DisplayName("when mock zero args then does not match one arg invocation")
    void whenMockZeroArgsThenDoesNotMatchOneArgInvocation() {
        val delegateResult = Value.of("delegate");
        broker.mock(FUNCTION_NAME, args(), Value.of("zero"));
        when(delegate.evaluateFunction(ArgumentMatchers.any())).thenReturn(delegateResult);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("arg")))).isEqualTo(delegateResult);
    }

    @Test
    @DisplayName("when mock one arg then matches one arg invocation")
    void whenMockOneArgThenMatchesOneArgInvocation() {
        broker.mock(FUNCTION_NAME, args(any()), Value.of("one"));

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("anything")))).isEqualTo(Value.of("one"));
    }

    @Test
    @DisplayName("when mock two args then matches two arg invocation")
    void whenMockTwoArgsThenMatchesTwoArgInvocation() {
        broker.mock(FUNCTION_NAME, args(any(), any()), Value.of("two"));

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("a"), Value.of("b"))))
                .isEqualTo(Value.of("two"));
    }

    @Test
    @DisplayName("when mock with multiple values then returns in sequence")
    void whenMockWithMultipleValuesThenReturnsInSequence() {
        val first  = Value.of("first");
        val second = Value.of("second");
        val third  = Value.of("third");
        broker.mock(FUNCTION_NAME, args(), first, second, third);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(first);
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(second);
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(third);
    }

    @Test
    @DisplayName("when sequence exhausted then sticks on last value")
    void whenSequenceExhaustedThenSticksOnLastValue() {
        val first = Value.of("first");
        val last  = Value.of("last");
        broker.mock(FUNCTION_NAME, args(), first, last);

        broker.evaluateFunction(invocation(FUNCTION_NAME)); // first
        broker.evaluateFunction(invocation(FUNCTION_NAME)); // last

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(last);
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(last);
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(last);
    }

    @Test
    @DisplayName("when sequence with one arg then arity must match")
    void whenSequenceWithOneArgThenArityMustMatch() {
        broker.mock(FUNCTION_NAME, args(any()), Value.of(1), Value.of(2), Value.of(3));

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("a")))).isEqualTo(Value.of(1));
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("b")))).isEqualTo(Value.of(2));
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("c")))).isEqualTo(Value.of(3));
    }

    @Test
    @DisplayName("when mock with no return values then throws exception")
    void whenMockWithNoReturnValuesThenThrowsException() {
        val argsParam = args();
        assertThatThrownBy(() -> broker.mock(FUNCTION_NAME, argsParam)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(MockingFunctionBroker.ERROR_NO_RETURN_VALUES);
    }

    @Test
    @DisplayName("when exact match then returns value on match")
    void whenExactMatchThenReturnsValueOnMatch() {
        val argument = Value.of("specific");
        val expected = Value.of("result");
        broker.mock(FUNCTION_NAME, args(eq(argument)), expected);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, argument))).isEqualTo(expected);
    }

    @Test
    @DisplayName("when exact match then delegates on mismatch")
    void whenExactMatchThenDelegatesOnMismatch() {
        val argument       = Value.of("specific");
        val delegateResult = Value.of("delegate");
        broker.mock(FUNCTION_NAME, args(eq(argument)), Value.of("mocked"));
        when(delegate.evaluateFunction(ArgumentMatchers.any())).thenReturn(delegateResult);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("different")))).isEqualTo(delegateResult);
    }

    @Test
    @DisplayName("when predicate match then matches predicate satisfying values")
    void whenPredicateMatchThenMatchesPredicateSatisfyingValues() {
        val expected = Value.of("number result");
        broker.mock(FUNCTION_NAME, args(anyNumber()), expected);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of(42)))).isEqualTo(expected);
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of(0)))).isEqualTo(expected);
    }

    @Test
    @DisplayName("when predicate match then delegates on predicate failure")
    void whenPredicateMatchThenDelegatesOnPredicateFailure() {
        val delegateResult = Value.of("delegate");
        broker.mock(FUNCTION_NAME, args(anyNumber()), Value.of("number result"));
        when(delegate.evaluateFunction(ArgumentMatchers.any())).thenReturn(delegateResult);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("text")))).isEqualTo(delegateResult);
    }

    @Test
    @DisplayName("when multiple matchers then all must match")
    void whenMultipleMatchersThenAllMustMatch() {
        val expected = Value.of("result");
        broker.mock(FUNCTION_NAME, args(eq(Value.of("a")), eq(Value.of("b"))), expected);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("a"), Value.of("b"))))
                .isEqualTo(expected);
    }

    @Test
    @DisplayName("when multiple matchers then delegates on partial match")
    void whenMultipleMatchersThenDelegatesOnPartialMatch() {
        val delegateResult = Value.of("delegate");
        broker.mock(FUNCTION_NAME, args(eq(Value.of("a")), eq(Value.of("b"))), Value.of("result"));
        when(delegate.evaluateFunction(ArgumentMatchers.any())).thenReturn(delegateResult);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("a"), Value.of("wrong"))))
                .isEqualTo(delegateResult);
    }

    @ParameterizedTest(name = "mock arity {0} vs invocation arity {1}")
    @MethodSource("arityMismatchCases")
    @DisplayName("when arity mismatch then delegates")
    void whenArityMismatchThenDelegates(int mockArity, int invocationArity) {
        val delegateResult = Value.of("delegate");
        val matchers       = new MockingFunctionBroker.ArgumentMatcher[mockArity];
        for (int i = 0; i < mockArity; i++) {
            matchers[i] = any();
        }
        broker.mock(FUNCTION_NAME, args(matchers), Value.of("mocked"));
        when(delegate.evaluateFunction(ArgumentMatchers.any())).thenReturn(delegateResult);

        val arguments = new Value[invocationArity];
        for (int i = 0; i < invocationArity; i++) {
            arguments[i] = Value.of(i);
        }

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, arguments))).isEqualTo(delegateResult);
    }

    static Stream<Arguments> arityMismatchCases() {
        return Stream.of(arguments(0, 1), arguments(0, 2), arguments(1, 0), arguments(1, 2), arguments(2, 0),
                arguments(2, 1), arguments(2, 3));
    }

    @Test
    @DisplayName("when multiple mocks match then most specific wins")
    void whenMultipleMocksMatchThenMostSpecificWins() {
        val anyResult   = Value.of("any");
        val exactResult = Value.of("exact");
        val specificArg = Value.of("specific");

        broker.mock(FUNCTION_NAME, args(any()), anyResult);
        broker.mock(FUNCTION_NAME, args(eq(specificArg)), exactResult);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, specificArg))).isEqualTo(exactResult);
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("other")))).isEqualTo(anyResult);
    }

    @Test
    @DisplayName("when multiple mocks match then registration order does not matter")
    void whenMultipleMocksMatchThenRegistrationOrderDoesNotMatter() {
        val anyResult   = Value.of("any");
        val exactResult = Value.of("exact");
        val specificArg = Value.of("specific");

        // Register exact BEFORE any. It should still work.
        broker.mock(FUNCTION_NAME, args(eq(specificArg)), exactResult);
        broker.mock(FUNCTION_NAME, args(any()), anyResult);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, specificArg))).isEqualTo(exactResult);
    }

    @Test
    @DisplayName("when exact and predicate both match then exact wins")
    void whenExactAndPredicateBothMatchThenExactWins() {
        val predicateResult = Value.of("predicate");
        val exactResult     = Value.of("exact");
        val argument        = Value.of("text");

        broker.mock(FUNCTION_NAME, args(anyText()), predicateResult);
        broker.mock(FUNCTION_NAME, args(eq(argument)), exactResult);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, argument))).isEqualTo(exactResult);
    }

    @Test
    @DisplayName("when predicate and any both match then predicate wins")
    void whenPredicateAndAnyBothMatchThenPredicateWins() {
        val anyResult       = Value.of("any");
        val predicateResult = Value.of("predicate");

        broker.mock(FUNCTION_NAME, args(any()), anyResult);
        broker.mock(FUNCTION_NAME, args(anyText()), predicateResult);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("text")))).isEqualTo(predicateResult);
    }

    @Test
    @DisplayName("when multiple arguments with mixed specificity then total specificity determines winner")
    void whenMultipleArgumentsWithMixedSpecificityThenTotalSpecificityDeterminesWinner() {
        val lowestResult  = Value.of("lowest");   // (any, any) = 0+0 = 0
        val mediumResult  = Value.of("medium");   // (exact, any) = 2+0 = 2
        val highestResult = Value.of("highest"); // (exact, exact) = 2+2 = 4

        val argA = Value.of("A");
        val argB = Value.of("B");

        broker.mock(FUNCTION_NAME, args(any(), any()), lowestResult);
        broker.mock(FUNCTION_NAME, args(eq(argA), any()), mediumResult);
        broker.mock(FUNCTION_NAME, args(eq(argA), eq(argB)), highestResult);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, argA, argB))).isEqualTo(highestResult);
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, argA, Value.of("X")))).isEqualTo(mediumResult);
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("X"), Value.of("Y"))))
                .isEqualTo(lowestResult);
    }

    @Test
    @DisplayName("when same function different arities then each arity independent")
    void whenSameFunctionDifferentAritiesThenEachArityIndependent() {
        broker.mock(FUNCTION_NAME, args(), Value.of("zero"));
        broker.mock(FUNCTION_NAME, args(any()), Value.of("one"));
        broker.mock(FUNCTION_NAME, args(any(), any()), Value.of("two"));

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(Value.of("zero"));
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("a")))).isEqualTo(Value.of("one"));
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("a"), Value.of("b"))))
                .isEqualTo(Value.of("two"));
    }

    @Test
    @DisplayName("when same function different arities then sequences are independent")
    void whenSameFunctionDifferentAritiesThenSequencesAreIndependent() {
        broker.mock(FUNCTION_NAME, args(), Value.of("z1"), Value.of("z2"));
        broker.mock(FUNCTION_NAME, args(any()), Value.of("o1"), Value.of("o2"));

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(Value.of("z1"));
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("x")))).isEqualTo(Value.of("o1"));
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(Value.of("z2"));
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("y")))).isEqualTo(Value.of("o2"));
    }

    @Test
    @DisplayName("when no mock registered then delegates to underlying broker")
    void whenNoMockRegisteredThenDelegatesToUnderlyingBroker() {
        val delegateResult = Value.of("delegate");
        when(delegate.evaluateFunction(ArgumentMatchers.any())).thenReturn(delegateResult);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("arg")))).isEqualTo(delegateResult);
        verify(delegate).evaluateFunction(ArgumentMatchers.any());
    }

    @Test
    @DisplayName("when mock for different function then delegates")
    void whenMockForDifferentFunctionThenDelegates() {
        val delegateResult = Value.of("delegate");
        broker.mock(OTHER_FUNCTION, args(), Value.of("other"));
        when(delegate.evaluateFunction(ArgumentMatchers.any())).thenReturn(delegateResult);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(delegateResult);
    }

    @Test
    @DisplayName("when get registered libraries then delegates to underlying broker")
    void whenGetRegisteredLibrariesThenDelegatesToUnderlyingBroker() {
        val libraries = List.<Class<?>>of(String.class, Integer.class);
        when(delegate.getRegisteredLibraries()).thenReturn(libraries);

        assertThat(broker.getRegisteredLibraries()).isEqualTo(libraries);
    }

    @Test
    @DisplayName("when has mock after registration then returns true")
    void whenHasMockAfterRegistrationThenReturnsTrue() {
        broker.mock(FUNCTION_NAME, args(), Value.of("value"));

        assertThat(broker.hasMock(FUNCTION_NAME)).isTrue();
    }

    @Test
    @DisplayName("when has mock without registration then returns false")
    void whenHasMockWithoutRegistrationThenReturnsFalse() {
        assertThat(broker.hasMock(FUNCTION_NAME)).isFalse();
    }

    @Test
    @DisplayName("when clear all mocks then removes all mocks")
    void whenClearAllMocksThenRemovesAllMocks() {
        broker.mock(FUNCTION_NAME, args(), Value.of("value1"));
        broker.mock(OTHER_FUNCTION, args(), Value.of("value2"));

        broker.clearAllMocks();

        assertThat(broker.hasMock(FUNCTION_NAME)).isFalse();
        assertThat(broker.hasMock(OTHER_FUNCTION)).isFalse();
    }

    @Test
    @DisplayName("when clear all mocks then subsequent calls delegate to underlying broker")
    void whenClearAllMocksThenSubsequentCallsDelegateToUnderlyingBroker() {
        val delegateResult = Value.of("delegate");
        broker.mock(FUNCTION_NAME, args(), Value.of("mocked"));
        when(delegate.evaluateFunction(ArgumentMatchers.any())).thenReturn(delegateResult);

        broker.clearAllMocks();

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(delegateResult);
    }

    @Test
    @DisplayName("when mock with invalid parameters then throws exception")
    void whenMockWithInvalidParametersThenThrowsException() {
        val invalidParameters = new SaplTestFixture.Parameters() {};
        val value             = Value.of("value");

        assertThatThrownBy(() -> broker.mock(FUNCTION_NAME, invalidParameters, value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(MockingFunctionBroker.ERROR_ARGUMENTS_MUST_USE_ARGS);
    }

    @Test
    @DisplayName("when any matcher then matches all values")
    void whenAnyMatcherThenMatchesAllValues() {
        val matcher = any();

        assertThat(matcher.matches(Value.of("text"))).isTrue();
        assertThat(matcher.matches(Value.of(42))).isTrue();
        assertThat(matcher.matches(Value.TRUE)).isTrue();
        assertThat(matcher.matches(Value.NULL)).isTrue();
    }

    @Test
    @DisplayName("when exact matcher then matches only equal values")
    void whenExactMatcherThenMatchesOnlyEqualValues() {
        val expected = Value.of("expected");
        val matcher  = eq(expected);

        assertThat(matcher.matches(Value.of("expected"))).isTrue();
        assertThat(matcher.matches(Value.of("different"))).isFalse();
        assertThat(matcher.matches(Value.of(42))).isFalse();
    }

    @Test
    @DisplayName("when predicate matcher then matches predicate satisfying values")
    void whenPredicateMatcherThenMatchesPredicateSatisfyingValues() {
        val matcher = matching(v -> v instanceof TextValue text && text.value().startsWith("prefix"));

        assertThat(matcher.matches(Value.of("prefix-value"))).isTrue();
        assertThat(matcher.matches(Value.of("prefixed"))).isTrue();
        assertThat(matcher.matches(Value.of("no-prefix"))).isFalse();
        assertThat(matcher.matches(Value.of(42))).isFalse();
    }

    @Test
    @DisplayName("when matchers have correct specificity")
    void whenMatchersHaveCorrectSpecificity() {
        assertThat(any().specificity()).isZero();
        assertThat(eq(Value.of("x")).specificity()).isEqualTo(2);
        assertThat(matching(v -> true).specificity()).isEqualTo(1);
        assertThat(anyText().specificity()).isEqualTo(1);
        assertThat(anyNumber().specificity()).isEqualTo(1);
    }

    @Test
    @DisplayName("when mocking time function then works with realistic scenario")
    void whenMockingTimeFunctionThenWorksWithRealisticScenario() {
        val monday  = Value.of("2025-01-06T10:00:00Z");
        val tuesday = Value.of("2025-01-07T10:00:00Z");

        broker.mock("time.dayOfWeek", args(eq(monday)), Value.of("MONDAY"));
        broker.mock("time.dayOfWeek", args(eq(tuesday)), Value.of("TUESDAY"));
        broker.mock("time.dayOfWeek", args(any()), Value.of("UNKNOWN"));

        assertThat(broker.evaluateFunction(invocation("time.dayOfWeek", monday))).isEqualTo(Value.of("MONDAY"));
        assertThat(broker.evaluateFunction(invocation("time.dayOfWeek", tuesday))).isEqualTo(Value.of("TUESDAY"));
        assertThat(broker.evaluateFunction(invocation("time.dayOfWeek", Value.of("2025-01-08"))))
                .isEqualTo(Value.of("UNKNOWN"));
    }

    @Test
    @DisplayName("when mocking with multiple functions then each function has independent mocks")
    void whenMockingWithMultipleFunctionsThenEachFunctionHasIndependentMocks() {
        broker.mock("fn.alpha", args(), Value.of("alpha"));
        broker.mock("fn.beta", args(), Value.of("beta"));
        broker.mock("fn.counter", args(), Value.of(1), Value.of(2));

        assertThat(broker.evaluateFunction(invocation("fn.alpha"))).isEqualTo(Value.of("alpha"));
        assertThat(broker.evaluateFunction(invocation("fn.beta"))).isEqualTo(Value.of("beta"));
        assertThat(broker.evaluateFunction(invocation("fn.counter"))).isEqualTo(Value.of(1));
        assertThat(broker.evaluateFunction(invocation("fn.counter"))).isEqualTo(Value.of(2));
        assertThat(broker.evaluateFunction(invocation("fn.alpha"))).isEqualTo(Value.of("alpha"));
    }

    @Test
    @DisplayName("when mock with undefined value then returns undefined")
    void whenMockWithUndefinedValueThenReturnsUndefined() {
        broker.mock(FUNCTION_NAME, args(), Value.UNDEFINED);

        val result = broker.evaluateFunction(invocation(FUNCTION_NAME));

        assertThat(result).isEqualTo(Value.UNDEFINED);
    }

    @Test
    @DisplayName("when mock with undefined value and args then returns undefined")
    void whenMockWithUndefinedValueAndArgsThenReturnsUndefined() {
        broker.mock(FUNCTION_NAME, args(any()), Value.UNDEFINED);

        val result = broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("test")));

        assertThat(result).isEqualTo(Value.UNDEFINED);
    }

    @Test
    @DisplayName("when mock with sequence including undefined then returns sequence correctly")
    void whenMockWithSequenceIncludingUndefinedThenReturnsSequenceCorrectly() {
        val first     = Value.of("defined");
        val undefined = Value.UNDEFINED;
        val last      = Value.of("also defined");
        broker.mock(FUNCTION_NAME, args(), first, undefined, last);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(first);
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(Value.UNDEFINED);
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(last);
    }

    @Test
    @DisplayName("when mock with undefined and exact matcher then returns undefined on match")
    void whenMockWithUndefinedAndExactMatcherThenReturnsUndefinedOnMatch() {
        val specificArg  = Value.of("missing_field");
        val successValue = Value.of("found");

        broker.mock(FUNCTION_NAME, args(eq(specificArg)), Value.UNDEFINED);
        broker.mock(FUNCTION_NAME, args(any()), successValue);

        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, specificArg))).isEqualTo(Value.UNDEFINED);
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("valid_field")))).isEqualTo(successValue);
    }

    @Test
    @DisplayName("when function invoked then records invocation")
    void whenFunctionInvokedThenRecordsInvocation() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));

        assertThat(broker.getInvocations()).hasSize(1);
        assertThat(broker.getInvocations().getFirst().functionName()).isEqualTo(FUNCTION_NAME);
    }

    @Test
    @DisplayName("when multiple invocations then records all")
    void whenMultipleInvocationsThenRecordsAll() {
        broker.mock(FUNCTION_NAME, args(any()), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("a")));
        broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("b")));
        broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("c")));

        assertThat(broker.getInvocations()).hasSize(3);
    }

    @Test
    @DisplayName("when invocation recorded then contains arguments")
    void whenInvocationRecordedThenContainsArguments() {
        broker.mock(FUNCTION_NAME, args(any(), any()), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("arg1"), Value.of("arg2")));

        val recorded = broker.getInvocations().getFirst();
        assertThat(recorded.arguments()).containsExactly(Value.of("arg1"), Value.of("arg2"));
    }

    @Test
    @DisplayName("when invocation recorded then has sequence number")
    void whenInvocationRecordedThenHasSequenceNumber() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));
        broker.mock(OTHER_FUNCTION, args(), Value.of("other"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));
        broker.evaluateFunction(invocation(OTHER_FUNCTION));
        broker.evaluateFunction(invocation(FUNCTION_NAME));

        val invocations = broker.getInvocations();
        assertThat(invocations.get(0).sequenceNumber()).isZero();
        assertThat(invocations.get(1).sequenceNumber()).isEqualTo(1);
        assertThat(invocations.get(2).sequenceNumber()).isEqualTo(2);
    }

    @Test
    @DisplayName("when get invocations for function then filters correctly")
    void whenGetInvocationsForFunctionThenFiltersCorrectly() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));
        broker.mock(OTHER_FUNCTION, args(), Value.of("other"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));
        broker.evaluateFunction(invocation(OTHER_FUNCTION));
        broker.evaluateFunction(invocation(FUNCTION_NAME));

        assertThat(broker.getInvocations(FUNCTION_NAME)).hasSize(2);
        assertThat(broker.getInvocations(OTHER_FUNCTION)).hasSize(1);
    }

    @Test
    @DisplayName("when clear invocations then keeps mocks but clears records")
    void whenClearInvocationsThenKeepsMocksButClearsRecords() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));
        assertThat(broker.getInvocations()).hasSize(1);

        broker.clearInvocations();

        assertThat(broker.getInvocations()).isEmpty();
        assertThat(broker.hasMock(FUNCTION_NAME)).isTrue();
        assertThat(broker.evaluateFunction(invocation(FUNCTION_NAME))).isEqualTo(Value.of("result"));
    }

    @Test
    @DisplayName("when clear all mocks then clears invocations too")
    void whenClearAllMocksThenClearsInvocationsToo() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));

        broker.clearAllMocks();

        assertThat(broker.getInvocations()).isEmpty();
    }

    @Test
    @DisplayName("when verify once then passes if called once")
    void whenVerifyOnceThenPassesIfCalledOnce() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));

        broker.verify(FUNCTION_NAME, args(), once());
    }

    @Test
    @DisplayName("when verify once then fails if never called")
    void whenVerifyOnceThenFailsIfNeverCalled() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));
        val argsParam  = args();
        val onceVerify = once();

        assertThatThrownBy(() -> broker.verify(FUNCTION_NAME, argsParam, onceVerify))
                .isInstanceOf(MockVerificationError.class).hasMessageContaining(onceVerify.failureMessage(0));
    }

    @Test
    @DisplayName("when verify once then fails if called multiple times")
    void whenVerifyOnceThenFailsIfCalledMultipleTimes() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));
        broker.evaluateFunction(invocation(FUNCTION_NAME));
        val argsParam  = args();
        val onceVerify = once();

        assertThatThrownBy(() -> broker.verify(FUNCTION_NAME, argsParam, onceVerify))
                .isInstanceOf(MockVerificationError.class).hasMessageContaining(onceVerify.failureMessage(2));
    }

    @Test
    @DisplayName("when verify never then passes if never called")
    void whenVerifyNeverThenPassesIfNeverCalled() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.verify(FUNCTION_NAME, args(), Times.never());
    }

    @Test
    @DisplayName("when verify never then fails if called")
    void whenVerifyNeverThenFailsIfCalled() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));
        val argsParam   = args();
        val neverVerify = Times.never();

        assertThatThrownBy(() -> broker.verify(FUNCTION_NAME, argsParam, neverVerify))
                .isInstanceOf(MockVerificationError.class).hasMessageContaining(neverVerify.failureMessage(1));
    }

    @Test
    @DisplayName("when verify times then passes if count matches")
    void whenVerifyTimesThenPassesIfCountMatches() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));
        broker.evaluateFunction(invocation(FUNCTION_NAME));
        broker.evaluateFunction(invocation(FUNCTION_NAME));

        broker.verify(FUNCTION_NAME, args(), times(3));
    }

    @Test
    @DisplayName("when verify at least then passes if count sufficient")
    void whenVerifyAtLeastThenPassesIfCountSufficient() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));
        broker.evaluateFunction(invocation(FUNCTION_NAME));
        broker.evaluateFunction(invocation(FUNCTION_NAME));

        broker.verify(FUNCTION_NAME, args(), atLeast(2));
        broker.verify(FUNCTION_NAME, args(), atLeast(3));
    }

    @Test
    @DisplayName("when verify at least then fails if count insufficient")
    void whenVerifyAtLeastThenFailsIfCountInsufficient() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));
        val argsParam     = args();
        val atLeastVerify = atLeast(2);

        assertThatThrownBy(() -> broker.verify(FUNCTION_NAME, argsParam, atLeastVerify))
                .isInstanceOf(MockVerificationError.class);
    }

    @Test
    @DisplayName("when verify at most then passes if count within limit")
    void whenVerifyAtMostThenPassesIfCountWithinLimit() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));
        broker.evaluateFunction(invocation(FUNCTION_NAME));

        broker.verify(FUNCTION_NAME, args(), atMost(3));
        broker.verify(FUNCTION_NAME, args(), atMost(2));
    }

    @Test
    @DisplayName("when verify at most then fails if count exceeds limit")
    void whenVerifyAtMostThenFailsIfCountExceedsLimit() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));
        broker.evaluateFunction(invocation(FUNCTION_NAME));
        broker.evaluateFunction(invocation(FUNCTION_NAME));
        val argsParam    = args();
        val atMostVerify = atMost(2);

        assertThatThrownBy(() -> broker.verify(FUNCTION_NAME, argsParam, atMostVerify))
                .isInstanceOf(MockVerificationError.class);
    }

    @Test
    @DisplayName("when verify with argument matchers then matches correctly")
    void whenVerifyWithArgumentMatchersThenMatchesCorrectly() {
        broker.mock(FUNCTION_NAME, args(any()), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("a")));
        broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("b")));
        broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("a")));

        broker.verify(FUNCTION_NAME, args(eq(Value.of("a"))), times(2));
        broker.verify(FUNCTION_NAME, args(eq(Value.of("b"))), once());
        broker.verify(FUNCTION_NAME, args(any()), times(3));
    }

    @Test
    @DisplayName("when verify with different arities then matches correctly")
    void whenVerifyWithDifferentAritiesThenMatchesCorrectly() {
        broker.mock(FUNCTION_NAME, args(), Value.of("zero"));
        broker.mock(FUNCTION_NAME, args(any()), Value.of("one"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));
        broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("x")));
        broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("y")));

        broker.verify(FUNCTION_NAME, args(), once());
        broker.verify(FUNCTION_NAME, args(any()), times(2));
    }

    @Test
    @DisplayName("when verify called then is convenience for at least once")
    void whenVerifyCalledThenIsConvenienceForAtLeastOnce() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME));
        broker.evaluateFunction(invocation(FUNCTION_NAME));

        broker.verifyCalled(FUNCTION_NAME, args());
    }

    @Test
    @DisplayName("when verify never called then is convenience for never")
    void whenVerifyNeverCalledThenIsConvenienceForNever() {
        broker.mock(FUNCTION_NAME, args(), Value.of("result"));

        broker.verifyNeverCalled(FUNCTION_NAME, args());
    }

    @Test
    @DisplayName("when verification fails then message shows recorded invocations")
    void whenVerificationFailsThenMessageShowsRecordedInvocations() {
        broker.mock(FUNCTION_NAME, args(any()), Value.of("result"));

        broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("arg1")));
        broker.evaluateFunction(invocation(FUNCTION_NAME, Value.of("arg2")));
        val otherValue = Value.of("other");
        val argsParam  = args(eq(otherValue));
        val onceVerify = once();

        assertThatThrownBy(() -> broker.verify(FUNCTION_NAME, argsParam, onceVerify))
                .isInstanceOf(MockVerificationError.class)
                .hasMessageContaining(MockingFunctionBroker.ERROR_VERIFICATION_RECORDED.formatted(FUNCTION_NAME));
    }

    @Test
    @DisplayName("when verification fails for unknown function then message indicates no invocations")
    void whenVerificationFailsForUnknownFunctionThenMessageIndicatesNoInvocations() {
        val argsParam  = args();
        val onceVerify = once();
        assertThatThrownBy(() -> broker.verify("unknown.function", argsParam, onceVerify))
                .isInstanceOf(MockVerificationError.class).hasMessageContaining(
                        MockingFunctionBroker.ERROR_VERIFICATION_NO_INVOCATIONS.formatted("unknown.function"));
    }

    @Test
    @DisplayName("when verify with invalid parameters then throws")
    void whenVerifyWithInvalidParametersThenThrows() {
        val invalidParams = new SaplTestFixture.Parameters() {};
        val onceVerify    = once();

        assertThatThrownBy(() -> broker.verify(FUNCTION_NAME, invalidParams, onceVerify))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(MockingFunctionBroker.ERROR_ARGUMENTS_MUST_USE_ARGS);
    }

    private static FunctionInvocation invocation(String functionName, Value... arguments) {
        return new FunctionInvocation(functionName, List.of(arguments));
    }
}
