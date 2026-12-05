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
package io.sapl.attributes.broker;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.AttributeDependencies;
import io.sapl.api.model.CapturedHeadValues;
import io.sapl.api.model.HeadKey;
import io.sapl.api.model.Occurrence;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.compiler.expressions.AttributeCompiler;
import io.sapl.util.ManualAttributeBroker;
import lombok.SneakyThrows;
import lombok.val;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Evaluation loop")
class EvaluationLoopTests {

    private static final AttributeFinderInvocation A      = invocation("test.a");
    private static final AttributeFinderInvocation B      = invocation("test.b");
    private static final Value                     POISON = Value.of("poison");

    private final ManualAttributeBroker       broker   = new ManualAttributeBroker();
    private final List<AttributeDependencies> results  = new CopyOnWriteArrayList<>();
    private final List<RuntimeException>      failures = new CopyOnWriteArrayList<>();
    private final AtomicInteger               ends     = new AtomicInteger();

    private EvaluationLoop<AttributeDependencies> start(
            Function<Map<AttributeFinderInvocation, AttributeBinding>, AttributeDependencies> evaluation) {
        return EvaluationLoop.start(broker, "subscription", evaluation, Function.identity(),
                (result, attributeBindings) -> results.add(result), failures::add, ends::incrementAndGet);
    }

    @Test
    @DisplayName("when the initial evaluation has no attribute dependencies then the loop ends without the attribute broker")
    void whenTheInitialEvaluationHasNoAttributeDependenciesThenTheLoopEndsWithoutTheBroker() {
        try (val loop = start(attributeBindings -> new AttributeDependencies())) {
            assertThat(List.of(results.size(), failures.size(), ends.get(), broker.opened.get())).containsExactly(1, 0,
                    1, 0);
        }
    }

    static Stream<Arguments> throwables() {
        return Stream.of(arguments("a runtime exception", new IllegalStateException("broken")),
                arguments("a stack overflow", new StackOverflowError("overflow")),
                arguments("an assertion error", new AssertionError("broken")));
    }

    @MethodSource("throwables")
    @ParameterizedTest(name = "{0}")
    @DisplayName("when the initial evaluation throws then the owner is told and the loop ends, because no value can arrive")
    void whenTheInitialEvaluationThrowsThenTheOwnerIsToldAndTheLoopEnds(String description, Throwable failure) {
        try (val loop = start(attributeBindings -> sneakyThrow(failure))) {
            assertThat(List.of(results.size(), failures.size(), ends.get(), broker.opened.get())).containsExactly(0, 1,
                    1, 0);
        }
    }

    @MethodSource("throwables")
    @ParameterizedTest(name = "{0}")
    @DisplayName("when an evaluation throws then the owner is told, the attribute dependencies stay and the next attribute bindings are evaluated")
    void whenAnEvaluationThrowsThenTheLoopKeepsItsDependenciesAndRecovers(String description, Throwable failure) {
        try (val loop = start(attributeBindings -> {
            val binding = attributeBindings.get(A);
            if (binding != null && POISON.equals(binding.value())) {
                sneakyThrow(failure);
            }
            return dependenciesOn(A);
        })) {
            broker.deliver(A, POISON);
            val afterTheFailure  = List.of(results.size(), failures.size(), ends.get());
            val keptDependencies = broker.attributeDependencies();
            broker.deliver(A, Value.TRUE);

            assertThat(List.of(afterTheFailure, keptDependencies, List.of(results.size(), failures.size(), ends.get())))
                    .containsExactly(List.of(1, 1, 0), Set.of(A), List.of(2, 1, 0));
        }
    }

    @Test
    @DisplayName("when a stack overflow is reported then the owner gets the message of the evaluation loop")
    void whenAnEvaluationOverflowsTheStackThenTheOwnerGetsTheMessageOfTheLoop() {
        try (val loop = start(attributeBindings -> sneakyThrow(new StackOverflowError("overflow")))) {
            assertThat(failures).singleElement(InstanceOfAssertFactories.THROWABLE)
                    .isInstanceOf(IllegalStateException.class).hasMessage(EvaluationLoop.ERROR_STACK_OVERFLOW);
        }
    }

    @Test
    @DisplayName("when an evaluation has no attribute dependency left then the loop ends and later attribute bindings are not evaluated")
    void whenNoAttributeDependencyIsLeftThenTheLoopEnds() {
        try (val loop = start(
                attributeBindings -> attributeBindings.isEmpty() ? dependenciesOn(A) : new AttributeDependencies())) {
            broker.deliver(A, Value.TRUE);
            val whenItEnded = List.of(results.size(), ends.get());
            broker.deliver(A, Value.FALSE);

            assertThat(List.of(whenItEnded, List.of(results.size(), ends.get()), broker.attributeDependencies()))
                    .containsExactly(List.of(2, 1), List.of(2, 1), Set.of(A));
        }
    }

    @Test
    @DisplayName("when the attribute dependencies change then the attribute broker is told the new ones")
    void whenTheAttributeDependenciesChangeThenTheBrokerIsToldTheNewOnes() {
        try (val loop = start(
                attributeBindings -> attributeBindings.isEmpty() ? dependenciesOn(A) : dependenciesOn(B))) {
            val initial = broker.attributeDependencies();
            broker.deliver(A, Value.TRUE);

            assertThat(List.of(initial, broker.attributeDependencies())).containsExactly(Set.of(A), Set.of(B));
        }
    }

    @Test
    @DisplayName("when the loop is closed then the attribute dependencies subscription is closed")
    void whenTheLoopIsClosedThenTheSubscriptionIsClosed() {
        start(attributeBindings -> dependenciesOn(A)).close();

        assertThat(List.of(broker.opened.get(), broker.closed.get())).containsExactly(1, 1);
    }

    @Test
    @DisplayName("head value capture loop: when a head dependency has a value then it is captured and the evaluation is repeated once")
    void whenAHeadDependencyHasAValueThenItIsCapturedAndTheEvaluationIsRepeated() {
        val captured    = new CapturedHeadValues();
        val headKey     = new HeadKey(HeadKey.nextId(), Value.UNDEFINED, Value.UNDEFINED);
        val binding     = new AttributeBinding(Value.of(1), Instant.EPOCH);
        val evaluations = new AtomicInteger();

        val result = EvaluationLoop.captureHeadValues(captured, Map.of(A, binding), () -> {
            evaluations.incrementAndGet();
            val attributeDependencies = new AttributeDependencies();
            if (captured.get(headKey) == null) {
                attributeDependencies.add(A, occurrence());
                attributeDependencies.addHeadDependency(headKey, A);
            }
            return attributeDependencies;
        }, Function.identity());

        assertThat(List.of(evaluations.get(), result.isEmpty(), captured.get(headKey).binding(), captured.get(A)))
                .containsExactly(2, true, binding, binding);
    }

    @Test
    @DisplayName("head value capture loop: a value already captured for an attribute dependency wins over newer attribute bindings")
    void whenAValueIsAlreadyCapturedForADependencyThenItWinsOverNewerAttributeBindings() {
        val captured = new CapturedHeadValues();
        val first    = new HeadKey(HeadKey.nextId(), Value.UNDEFINED, Value.UNDEFINED);
        val second   = new HeadKey(HeadKey.nextId(), Value.UNDEFINED, Value.UNDEFINED);
        val old      = new AttributeBinding(Value.of(1), Instant.EPOCH);
        val newer    = new AttributeBinding(Value.of(2), Instant.EPOCH.plusSeconds(1));

        captured.capture(headDependency(first), Map.of(A, old));
        captured.capture(headDependency(second), Map.of(A, newer));

        assertThat(List.of(captured.get(first).binding(), captured.get(second).binding())).containsExactly(old, old);
    }

    private static AttributeDependencies headDependency(HeadKey headKey) {
        val attributeDependencies = dependenciesOn(A);
        attributeDependencies.addHeadDependency(headKey, A);
        return attributeDependencies;
    }

    private static AttributeDependencies dependenciesOn(AttributeFinderInvocation invocation) {
        val attributeDependencies = new AttributeDependencies();
        attributeDependencies.add(invocation, occurrence());
        return attributeDependencies;
    }

    private static Occurrence occurrence() {
        return new Occurrence(new SourceLocation("test.sapl", null, 0, 0, 1, 1));
    }

    private static AttributeFinderInvocation invocation(String attributeName) {
        return new AttributeFinderInvocation("test-pdp", attributeName, List.of(), AttributeCompiler.DEFAULT_OPTIONS,
                new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT));
    }

    @SneakyThrows
    private static <T> T sneakyThrow(Throwable failure) {
        throw failure;
    }
}
