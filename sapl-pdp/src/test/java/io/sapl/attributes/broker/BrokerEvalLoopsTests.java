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

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.AttributeDependencies;
import io.sapl.api.model.CapturedHeadValues;
import io.sapl.api.model.Occurrence;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Failure-path tests for the blocking eval-loop helper. The operator contract
 * is that a failing evaluator surfaces as
 * the checked {@link EvaluationException} the Javadoc promises, never as an
 * indefinite block on the calling thread.
 */
@DisplayName("BrokerEvalLoops")
class BrokerEvalLoopsTests {

    private static final AttributeAccessContext CTX = new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT,
            Value.EMPTY_OBJECT);

    private static AttributeFinderInvocation liveKey() {
        val invocation = new AttributeFinderInvocation("test-pdp", "test.attribute", List.of(), new AttributeOptions(
                Duration.ofSeconds(1), Duration.ofMillis(100), Duration.ofMillis(100), Duration.ZERO, 0L, false), CTX);
        return invocation;
    }

    private static AttributeDependencies dependenciesOn(AttributeFinderInvocation key) {
        val attributeDependencies = new AttributeDependencies();
        attributeDependencies.add(key, new Occurrence(new SourceLocation("test.sapl", null, 0, 0, 1, 1)));
        return attributeDependencies;
    }

    /**
     * Broker that fires the consumer callback once, asynchronously, on a separate
     * thread. Any throw from the callback
     * escapes onto that thread, mirroring how the real broker dispatches off the
     * caller's thread. The caller is left
     * blocked on the future unless the helper routes the failure to it.
     */
    private static AttributeBroker asyncFiringBroker(AttributeFinderInvocation key) {
        return new AttributeBroker() {
            @Override
            public AttributeDependenciesSubscription open(String subscriptionId,
                    Set<AttributeFinderInvocation> initialAttributeDependencies, AttributeUpdateListener onUpdate) {
                val snapshot = new AttributeBinding(Value.of("ready"), Instant.parse("2026-05-17T12:00:00Z"));
                val thread   = new Thread(() -> {
                                 try {
                                     onUpdate.onUpdate(Map.of(key, snapshot));
                                 } catch (RuntimeException ignored) {
                                     // The real broker swallows callback throws. The helper must
                                     // not depend on the broker re-surfacing them to the caller.
                                 }
                             });
                thread.setDaemon(true);
                thread.start();
                return () -> {};
            }

            @Override
            public void close() {
                // no-op
            }
        };
    }

    /**
     * Broker that fires the consumer callback {@code fires} times, synchronously,
     * on the calling thread, swallowing any
     * throw (mirroring the real broker's dispatch). Lets a test drive multiple
     * fires deterministically.
     */
    private static AttributeBroker syncFiringBroker(AttributeFinderInvocation key, int fires) {
        return new AttributeBroker() {
            @Override
            public AttributeDependenciesSubscription open(String subscriptionId,
                    Set<AttributeFinderInvocation> initialAttributeDependencies, AttributeUpdateListener onUpdate) {
                val snapshot = new AttributeBinding(Value.of("ready"), Instant.parse("2026-05-17T12:00:00Z"));
                for (int i = 0; i < fires; i++) {
                    try {
                        onUpdate.onUpdate(Map.of(key, snapshot));
                    } catch (RuntimeException ignored) {
                        // The real broker swallows callback throws on its dispatch thread.
                    }
                }
                return () -> {};
            }

            @Override
            public void close() {
                // no-op
            }
        };
    }

    @Nested
    @DisplayName("awaitFirstResult failure propagation")
    class AwaitFirstResultFailures {

        @Test
        @DisplayName("when the evaluator throws on an async broker fire then EvaluationException is thrown instead of blocking forever")
        void whenEvaluatorThrowsOnAsyncFireThenEvaluationExceptionInsteadOfHang() {
            val                                                                                            key                       = liveKey();
            val                                                                                            broker                    = asyncFiringBroker(
                    key);
            final BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, String> evaluator                 = (
                    snapshot, captured) -> {
                                                                                                                                         throw new IllegalStateException(
                                                                                                                                                 "evaluator boom");
                                                                                                                                     };
            final BiFunction<String, Map<AttributeFinderInvocation, AttributeBinding>, String>             builder                   = (
                    r, snap) -> r;
            final Function<String, AttributeDependencies>                                                  nextAttributeDependencies = r -> dependenciesOn(
                    key);

            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertThatExceptionOfType(EvaluationException.class)
                    .isThrownBy(() -> BrokerEvalLoops.awaitFirstResult(broker, "sub", Set.of(key), evaluator, builder,
                            nextAttributeDependencies))
                    .withRootCauseInstanceOf(IllegalStateException.class).withMessageContaining("evaluator boom"));
        }

        @Test
        @DisplayName("when the evaluator overflows the stack on an async broker fire then EvaluationException is thrown")
        void whenEvaluatorOverflowsTheStackOnAsyncFireThenEvaluationException() {
            val                                                                                            key       = liveKey();
            val                                                                                            broker    = asyncFiringBroker(
                    key);
            final BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, String> evaluator = (
                    snapshot, captured) -> {
                                                                                                                         throw new StackOverflowError();
                                                                                                                     };

            assertTimeoutPreemptively(Duration.ofSeconds(2),
                    () -> assertThatExceptionOfType(EvaluationException.class)
                            .isThrownBy(() -> BrokerEvalLoops.awaitFirstResult(broker, "sub", Set.of(key), evaluator,
                                    (r, snap) -> r, r -> dependenciesOn(key)))
                            .withRootCauseInstanceOf(StackOverflowError.class));
        }

        @Test
        @DisplayName("when nextAttributeDependencies throws on an async broker fire then EvaluationException is thrown instead of blocking forever")
        void whenNextDepsThrowsOnAsyncFireThenEvaluationExceptionInsteadOfHang() {
            val                                                                                            key                       = liveKey();
            val                                                                                            broker                    = asyncFiringBroker(
                    key);
            final BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, String> evaluator                 = (
                    snapshot, captured) -> "value";
            final BiFunction<String, Map<AttributeFinderInvocation, AttributeBinding>, String>             builder                   = (
                    r, snap) -> null;
            final Function<String, AttributeDependencies>                                                  nextAttributeDependencies = r -> {
                                                                                                                                         throw new IllegalStateException(
                                                                                                                                                 "nextAttributeDependencies boom");
                                                                                                                                     };

            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertThatExceptionOfType(EvaluationException.class)
                    .isThrownBy(() -> BrokerEvalLoops.awaitFirstResult(broker, "sub", Set.of(key), evaluator, builder,
                            nextAttributeDependencies))
                    .withRootCauseInstanceOf(IllegalStateException.class)
                    .withMessageContaining("nextAttributeDependencies boom"));
        }

        @Test
        @DisplayName("when the builder produces a value then awaitFirstResult returns it")
        void whenBuilderProducesValueThenReturned() {
            val                                                                                            key                       = liveKey();
            val                                                                                            broker                    = asyncFiringBroker(
                    key);
            final BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, String> evaluator                 = (
                    snapshot, captured) -> "value";
            final BiFunction<String, Map<AttributeFinderInvocation, AttributeBinding>, String>             builder                   = (
                    r, snap) -> "done:" + r;
            final Function<String, AttributeDependencies>                                                  nextAttributeDependencies = r -> dependenciesOn(
                    key);

            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertThat(BrokerEvalLoops.awaitFirstResult(broker,
                    "sub", Set.of(key), evaluator, builder, nextAttributeDependencies)).isEqualTo("done:value"));
        }
    }

    /**
     * Streaming counterpart to {@link AwaitFirstResultFailures}. The real broker
     * swallows a callback throw on its
     * dispatch thread and holds no decision sink, so the eval loop itself must
     * surface the failure to the subscriber.
     * These tests prove the throw reaches {@code onInternalError} despite the
     * swallow.
     */
    @Nested
    @DisplayName("openWithHead failure propagation")
    class OpenWithHeadFailures {

        private void assertOnInternalErrorFires(
                BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, String> evaluator,
                BiConsumer<String, Map<AttributeFinderInvocation, AttributeBinding>> onResult,
                Function<String, AttributeDependencies> nextAttributeDependencies, String expectedMessage) {
            val                              key             = liveKey();
            val                              broker          = asyncFiringBroker(key);
            val                              captured        = new CompletableFuture<RuntimeException>();
            final Consumer<RuntimeException> onInternalError = captured::complete;

            BrokerEvalLoops.openWithHead(broker, "sub", Set.of(key), evaluator, onResult, nextAttributeDependencies,
                    onInternalError);

            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertThat(captured.get())
                    .isInstanceOf(IllegalStateException.class).hasMessage(expectedMessage));
        }

        @Test
        @DisplayName("when the evaluator throws then onInternalError fires despite the broker swallowing the throw")
        void whenEvaluatorThrowsThenOnInternalErrorFires() {
            final BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, String> evaluator = (
                    snapshot, captured) -> {
                throw new IllegalStateException("evaluator boom");
            };
            assertOnInternalErrorFires(evaluator, (r, snap) -> {}, r -> dependenciesOn(liveKey()), "evaluator boom");
        }

        @Test
        @DisplayName("when the evaluator overflows the stack then onInternalError fires")
        void whenEvaluatorOverflowsTheStackThenOnInternalErrorFires() {
            final BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, String> evaluator = (
                    snapshot, captured) -> {
                throw new StackOverflowError();
            };
            assertOnInternalErrorFires(evaluator, (r, snap) -> {}, r -> dependenciesOn(liveKey()),
                    BrokerEvalLoops.ERROR_STACK_OVERFLOW);
        }

        @Test
        @DisplayName("when onResult throws then onInternalError fires despite the broker swallowing the throw")
        void whenOnResultThrowsThenOnInternalErrorFires() {
            final BiConsumer<String, Map<AttributeFinderInvocation, AttributeBinding>> onResult = (r, snap) -> {
                throw new IllegalStateException("onResult boom");
            };
            assertOnInternalErrorFires((snapshot, captured) -> "value", onResult, r -> dependenciesOn(liveKey()),
                    "onResult boom");
        }

        @Test
        @DisplayName("when nextAttributeDependencies throws then onInternalError fires despite the broker swallowing the throw")
        void whenNextDepsThrowsThenOnInternalErrorFires() {
            final Function<String, AttributeDependencies> nextAttributeDependencies = r -> {
                throw new IllegalStateException("nextAttributeDependencies boom");
            };
            assertOnInternalErrorFires((snapshot, captured) -> "value", (r, snap) -> {}, nextAttributeDependencies,
                    "nextAttributeDependencies boom");
        }

        @Test
        @DisplayName("after a callback throw the loop terminates: later broker fires do not re-evaluate")
        void whenCallbackThrowsThenLoopStopsReevaluating() {
            val                                                                                            key          = liveKey();
            val                                                                                            broker       = syncFiringBroker(
                    key, 2);
            val                                                                                            evalCount    = new AtomicInteger();
            val                                                                                            terminations = new AtomicInteger();
            final BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, String> evaluator    = (
                    snapshot, captured) -> {
                                                                                                                            evalCount
                                                                                                                                    .incrementAndGet();
                                                                                                                            throw new IllegalStateException(
                                                                                                                                    "evaluator boom");
                                                                                                                        };

            BrokerEvalLoops.openWithHead(broker, "sub", Set.of(key), evaluator, (r, snap) -> {},
                    r -> dependenciesOn(liveKey()), cause -> terminations.incrementAndGet());

            assertThat(evalCount).hasValue(1);
            assertThat(terminations).hasValue(1);
        }

        @Test
        @DisplayName("when the policy collapses to no attribute dependencies the loop terminates once with a null cause")
        void whenNextDepsEmptyThenOnTerminateCalledWithNullCause() {
            val                                                                                            key           = liveKey();
            val                                                                                            broker        = syncFiringBroker(
                    key, 2);
            val                                                                                            evalCount     = new AtomicInteger();
            val                                                                                            terminations  = new AtomicInteger();
            val                                                                                            capturedCause = new AtomicReference<RuntimeException>(
                    new IllegalStateException("sentinel"));
            final BiFunction<Map<AttributeFinderInvocation, AttributeBinding>, CapturedHeadValues, String> evaluator     = (
                    snapshot, captured) -> {
                                                                                                                             evalCount
                                                                                                                                     .incrementAndGet();
                                                                                                                             return "value";
                                                                                                                         };

            BrokerEvalLoops.openWithHead(broker, "sub", Set.of(key), evaluator, (r, snap) -> {},
                    r -> new AttributeDependencies(), cause -> {
                        terminations.incrementAndGet();
                        capturedCause.set(cause);
                    });

            assertThat(evalCount).hasValue(1);
            assertThat(terminations).hasValue(1);
            assertThat(capturedCause.get()).isNull();
        }
    }
}
