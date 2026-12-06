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
package io.sapl.spring.pep.streaming;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import io.sapl.api.pdp.AuthorizationDecision;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Tests for {@link TransitionSignals}, the subscriber-side helper that
 * translates the streaming PEP's non-terminal
 * boundary exceptions ({@link AccessDeniedException} for suspend boundaries,
 * {@link AccessGrantedException} for grant
 * boundaries) into ordinary callbacks and optional substitute emissions.
 * <p>
 * Test pattern mirrors the streaming PEP's actual output shape: a
 * {@code flatMap} barrier that raises boundary
 * exceptions per item. That barrier is what makes {@code onErrorContinue} work.
 * Tests must reproduce it for the helper
 * to behave under test as it does in production.
 */
class TransitionSignalsTests {

    private static final String ERROR_OTHER     = "Other error";
    private static final String SUSPEND_MESSAGE = "Stream suspended";

    private static Flux<String> pepLikeFlux(String... pattern) {
        return Flux.fromArray(pattern).flatMap(item -> switch (item) {
        case "SUSPEND" -> Mono.error(new AccessDeniedException(SUSPEND_MESSAGE));
        case "GRANT"   -> Mono.<String>error(new AccessGrantedException(AuthorizationDecision.PERMIT));
        case "ERROR"   -> Mono.<String>error(new RuntimeException(ERROR_OTHER));
        default        -> Mono.just(item);
        });
    }

    @Nested
    @DisplayName("onSuspend (observe-only)")
    class OnSuspendObserveOnly {

        @Test
        @DisplayName("invokes observer per suspend and continues")
        void invokesObserverPerSuspendAndContinues() {
            val captured = new ArrayList<String>();
            val source   = pepLikeFlux("A", "SUSPEND", "B", "SUSPEND", "C");

            StepVerifier.create(TransitionSignals.onSuspend(source, e -> captured.add(e.getMessage())))
                    .expectNext("A", "B", "C").verifyComplete();

            assertThat(captured).containsExactly(SUSPEND_MESSAGE, SUSPEND_MESSAGE);
        }

        @Test
        @DisplayName("does not invoke observer when no suspend signals")
        void doesNotInvokeObserverWhenNoSuspendSignals() {
            val count  = new AtomicInteger();
            val source = pepLikeFlux("A", "B", "C");

            StepVerifier.create(TransitionSignals.onSuspend(source, e -> count.incrementAndGet()))
                    .expectNext("A", "B", "C").verifyComplete();

            assertThat(count.get()).isZero();
        }

        @Test
        @DisplayName("completes when source is empty")
        void completesWhenSourceIsEmpty() {
            StepVerifier.create(TransitionSignals.onSuspend(Flux.<String>empty(), e -> {})).verifyComplete();
        }

        @Test
        @DisplayName("completes when all signals are suspend")
        void completesWhenAllSignalsAreSuspend() {
            val source = pepLikeFlux("SUSPEND", "SUSPEND");

            StepVerifier.create(TransitionSignals.onSuspend(source, e -> {})).verifyComplete();
        }

        @Test
        @DisplayName("propagates non boundary errors")
        void propagatesNonBoundaryErrors() {
            val count  = new AtomicInteger();
            val source = pepLikeFlux("A", "SUSPEND", "ERROR");

            StepVerifier.create(TransitionSignals.onSuspend(source, e -> count.incrementAndGet())).expectNext("A")
                    .expectError(RuntimeException.class).verify();

            assertThat(count.get()).isEqualTo(1);
        }

        @Test
        @DisplayName("ignores grant boundary")
        void ignoresGrantBoundary() {
            val count  = new AtomicInteger();
            val source = pepLikeFlux("A", "GRANT", "B");

            StepVerifier.create(TransitionSignals.onSuspend(source, e -> count.incrementAndGet())).expectNext("A", "B")
                    .verifyComplete();

            assertThat(count.get()).isZero();
        }
    }

    @Nested
    @DisplayName("onSuspend (observe and emit substitute)")
    class OnSuspendWithSubstitute {

        @Test
        @DisplayName("emits substitute per suspend boundary")
        void emitsSubstitutePerSuspendBoundary() {
            val source = pepLikeFlux("A", "SUSPEND", "B", "SUSPEND", "C");

            StepVerifier.create(TransitionSignals.onSuspend(source, e -> {}, () -> "SUB"))
                    .expectNext("A", "SUB", "B", "SUB", "C").verifyComplete();
        }

        @Test
        @DisplayName("invokes observer and emits substitute")
        void invokesObserverAndEmitsSubstitute() {
            val captured = new ArrayList<String>();
            val source   = pepLikeFlux("A", "SUSPEND", "B");

            StepVerifier.create(TransitionSignals.onSuspend(source, e -> captured.add(e.getMessage()), () -> "SUB"))
                    .expectNext("A", "SUB", "B").verifyComplete();

            assertThat(captured).containsExactly(SUSPEND_MESSAGE);
        }

        @Test
        @DisplayName("invokes supplier freshly per suspend boundary")
        void invokesSupplierFreshlyPerSuspendBoundary() {
            val counter = new AtomicInteger();
            val source  = pepLikeFlux("SUSPEND", "SUSPEND", "SUSPEND");

            StepVerifier.create(TransitionSignals.onSuspend(source, e -> {}, () -> "R" + counter.incrementAndGet()))
                    .expectNext("R1", "R2", "R3").verifyComplete();
        }

        @Test
        @DisplayName("preserves ordering across suspend boundaries")
        void preservesOrderingAcrossSuspendBoundaries() {
            val source = pepLikeFlux("1", "SUSPEND", "2", "SUSPEND", "3");

            StepVerifier.create(TransitionSignals.onSuspend(source, e -> {}, () -> "X"))
                    .expectNext("1", "X", "2", "X", "3").verifyComplete();
        }

        @Test
        @DisplayName("propagates non boundary errors after emitting substitute")
        void propagatesNonBoundaryErrorsAfterEmittingSubstitute() {
            val source = pepLikeFlux("A", "SUSPEND", "ERROR");

            StepVerifier.create(TransitionSignals.onSuspend(source, e -> {}, () -> "SUB")).expectNext("A", "SUB")
                    .expectError(RuntimeException.class).verify();
        }

        @Test
        @DisplayName("works with non string element type")
        void worksWithNonStringElementType() {
            Flux<Integer> source = Flux.just(1, 2, 3).flatMap(i -> {
                if (i == 2) {
                    return Mono.<Integer>error(new AccessDeniedException(SUSPEND_MESSAGE));
                }
                return Mono.just(i);
            });

            StepVerifier.create(TransitionSignals.onSuspend(source, e -> {}, () -> -1)).expectNext(1, -1, 3)
                    .verifyComplete();
        }
    }

    @Nested
    @DisplayName("onGranted (observe-only)")
    class OnGrantedObserveOnly {

        @Test
        @DisplayName("invokes observer per grant and continues")
        void invokesObserverPerGrantAndContinues() {
            val captured = new ArrayList<String>();
            val source   = pepLikeFlux("A", "GRANT", "B", "GRANT", "C");

            StepVerifier.create(TransitionSignals.onGranted(source, e -> captured.add(e.getMessage())))
                    .expectNext("A", "B", "C").verifyComplete();

            assertThat(captured).hasSize(2);
        }

        @Test
        @DisplayName("ignores suspend boundary")
        void ignoresSuspendBoundary() {
            val count  = new AtomicInteger();
            val source = pepLikeFlux("A", "SUSPEND", "B");

            StepVerifier.create(TransitionSignals.onGranted(source, e -> count.incrementAndGet())).expectNext("A", "B")
                    .verifyComplete();

            assertThat(count.get()).isZero();
        }

        @Test
        @DisplayName("propagates non boundary errors")
        void propagatesNonBoundaryErrors() {
            val source = pepLikeFlux("A", "GRANT", "ERROR");

            StepVerifier.create(TransitionSignals.onGranted(source, e -> {})).expectNext("A")
                    .expectError(RuntimeException.class).verify();
        }
    }

    @Nested
    @DisplayName("onGranted (observe and emit substitute)")
    class OnGrantedWithSubstitute {

        @Test
        @DisplayName("emits substitute per grant boundary")
        void emitsSubstitutePerGrantBoundary() {
            val source = pepLikeFlux("A", "GRANT", "B");

            StepVerifier.create(TransitionSignals.onGranted(source, e -> {}, () -> "RESUMED"))
                    .expectNext("A", "RESUMED", "B").verifyComplete();
        }

        @Test
        @DisplayName("invokes observer and emits")
        void invokesObserverAndEmits() {
            val captured = new AtomicInteger();
            val source   = pepLikeFlux("A", "GRANT", "B");

            StepVerifier.create(TransitionSignals.onGranted(source, e -> captured.incrementAndGet(), () -> "R"))
                    .expectNext("A", "R", "B").verifyComplete();

            assertThat(captured.get()).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("onTransitions (observe both directions)")
    class OnTransitionsObserveOnly {

        @Test
        @DisplayName("observes both boundaries")
        void observesBothBoundaries() {
            val suspendCount = new AtomicInteger();
            val grantCount   = new AtomicInteger();
            val source       = pepLikeFlux("A", "SUSPEND", "B", "GRANT", "C", "SUSPEND", "D");

            StepVerifier.create(TransitionSignals.onTransitions(source, s -> suspendCount.incrementAndGet(),
                    g -> grantCount.incrementAndGet())).expectNext("A", "B", "C", "D").verifyComplete();

            assertThat(suspendCount.get()).isEqualTo(2);
            assertThat(grantCount.get()).isEqualTo(1);
        }

        @Test
        @DisplayName("propagates non boundary errors")
        void propagatesNonBoundaryErrors() {
            val source = pepLikeFlux("A", "SUSPEND", "ERROR");

            StepVerifier.create(TransitionSignals.onTransitions(source, s -> {}, g -> {})).expectNext("A")
                    .expectError(RuntimeException.class).verify();
        }

        @Test
        @DisplayName("completes when source is empty")
        void completesWhenSourceIsEmpty() {
            StepVerifier.create(TransitionSignals.onTransitions(Flux.<String>empty(), s -> {}, g -> {}))
                    .verifyComplete();
        }
    }

    @Nested
    @DisplayName("substitution path ordering under load")
    class SubstitutionPathOrderingUnderLoad {

        @Test
        @DisplayName("items and boundary substitutes stay in strict source order under a demand-limited subscriber")
        void preservesOrderingUnderBoundedDownstreamDemand() {
            val source = pepLikeFlux("A", "SUSPEND", "B", "SUSPEND", "C");

            // Drawing one item at a time must never let a boundary substitute overtake the
            // data item it marks. Ordering is a correctness invariant, not a convenience.
            StepVerifier.create(TransitionSignals.onSuspend(source, e -> {}, () -> "SUB"), 1L).expectNext("A")
                    .thenRequest(1).expectNext("SUB").thenRequest(1).expectNext("B").thenRequest(1).expectNext("SUB")
                    .thenRequest(1).expectNext("C").verifyComplete();
        }
    }

    @Nested
    @DisplayName("onTransitions (observe and emit per-direction substitutes)")
    class OnTransitionsWithSubstitute {

        @Test
        @DisplayName("emits direction specific substitutes")
        void emitsDirectionSpecificSubstitutes() {
            val suspendCount = new AtomicInteger();
            val grantCount   = new AtomicInteger();
            val source       = pepLikeFlux("A", "SUSPEND", "B", "GRANT", "C");

            StepVerifier
                    .create(TransitionSignals.onTransitions(source, s -> suspendCount.incrementAndGet(), () -> "S",
                            g -> grantCount.incrementAndGet(), () -> "G"))
                    .expectNext("A", "S", "B", "G", "C").verifyComplete();

            assertThat(suspendCount.get()).isEqualTo(1);
            assertThat(grantCount.get()).isEqualTo(1);
        }

        @Test
        @DisplayName("preserves ordering with interleaved boundaries")
        void preservesOrderingWithInterleavedBoundaries() {
            val source = pepLikeFlux("SUSPEND", "1", "GRANT", "2", "SUSPEND");

            StepVerifier.create(TransitionSignals.onTransitions(source, s -> {}, () -> "S", g -> {}, () -> "G"))
                    .expectNext("S", "1", "G", "2", "S").verifyComplete();
        }

        @Test
        @DisplayName("propagates non boundary errors")
        void propagatesNonBoundaryErrors() {
            val source = pepLikeFlux("A", "SUSPEND", "ERROR");

            StepVerifier.create(TransitionSignals.onTransitions(source, s -> {}, () -> "S", g -> {}, () -> "G"))
                    .expectNext("A", "S").expectError(RuntimeException.class).verify();
        }
    }
}
