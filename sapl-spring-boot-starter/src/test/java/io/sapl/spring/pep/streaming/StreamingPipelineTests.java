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
import static org.assertj.core.api.Assertions.assertThatObject;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.spring.pep.constraints.EnforcementPlan;
import io.sapl.spring.pep.constraints.EnforcementResult;
import io.sapl.spring.util.Maybe;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

/**
 * Integration tests for {@link StreamingPipeline}: drives the full Reactor
 * adapter end-to-end with controlled PDP and
 * RAP sources to validate observable subscriber behaviour, the lazy RAP
 * subscription lifecycle, and per-item
 * enforcement plumbing.
 * <p>
 * Two complementary nested suites:
 * <ul>
 * <li>{@code ItemFlow} (Layer C) validates events the pipeline constructs
 * from RAP payloads as a function of current
 * FSM state. Spec source: "Pre-classification B" diagram.</li>
 * <li>{@code Lifecycle} (Layer D) validates Reactor lifecycle propagation:
 * RAP completion / error, PDP error, DENY
 * termination, boundary signals under {@code signalTransitions}, RAP
 * subscription lazy / pause-and-resume.</li>
 * </ul>
 */
@Timeout(10)
@ExtendWith(MockitoExtension.class)
class StreamingPipelineTests {

    @Mock
    EnforcementPlan mockedPlan;

    private static final Duration TIMEOUT = Duration.ofSeconds(2);

    /** Small harness for driving the pipeline with controlled sources. */
    private static final class Harness {

        Sinks.Many<AuthorizationDecision> pdp                        = Sinks.many().unicast().onBackpressureBuffer();
        Sinks.Many<Object>                rap                        = Sinks.many().unicast().onBackpressureBuffer();
        EnforcementPlan                   plan                       = new EnforcementPlan(Map.of());
        AtomicInteger                     rapSupplierInvocationCount = new AtomicInteger();
        boolean                           signalTransitions;

        Flux<Object> create() {
            Supplier<Flux<Object>> supplier = () -> {
                rapSupplierInvocationCount.incrementAndGet();
                return rap.asFlux();
            };
            return StreamingPipeline.create(pdp.asFlux(), d -> plan, supplier, signalTransitions);
        }

        void emitPermit() {
            if (rapSupplierInvocationCount.get() > 0 && rap.currentSubscriberCount() == 0) {
                rap = Sinks.many().unicast().onBackpressureBuffer();
            }
            pdp.tryEmitNext(AuthorizationDecision.PERMIT);
        }

        void emitSuspend() {
            pdp.tryEmitNext(AuthorizationDecision.SUSPEND);
        }

        void emitDeny() {
            pdp.tryEmitNext(AuthorizationDecision.DENY);
        }

        void completePdp() {
            pdp.tryEmitComplete();
        }

        void errorPdp(Throwable t) {
            pdp.tryEmitError(t);
        }

        void emitRap(Object v) {
            rap.tryEmitNext(v);
        }

        void completeRap() {
            rap.tryEmitComplete();
        }

        void errorRap(Throwable t) {
            rap.tryEmitError(t);
        }
    }

    @Nested
    @DisplayName("ItemFlow (Layer C): per-item routing through the pipeline")
    class ItemFlow {

        @Test
        @DisplayName("rap supplier is not invoked before first permit")
        void rapSupplierIsNotInvokedBeforeFirstPermit() {
            val h   = new Harness();
            val out = h.create();

            // Subscribe and push items before any PERMIT. The supplier
            // should not be invoked because the pipeline subscribes RAP
            // only on first PERMIT.
            StepVerifier.create(out.take(Duration.ofMillis(200))).then(h::emitSuspend).verifyComplete();

            assertThat(h.rapSupplierInvocationCount.get()).isZero();
        }

        @Test
        @DisplayName("rap supplier is invoked on first permit")
        void rapSupplierIsInvokedOnFirstPermit() {
            val h   = new Harness();
            val out = h.create();

            StepVerifier.create(out.take(Duration.ofMillis(200))).then(h::emitPermit).verifyComplete();

            assertThat(h.rapSupplierInvocationCount.get()).isEqualTo(1);
        }

        @Test
        @DisplayName("permitting items are emitted downstream")
        void permittingItemsAreEmittedDownstream() {
            val h   = new Harness();
            val out = h.create();

            StepVerifier.create(out.take(2)).then(h::emitPermit).then(() -> h.emitRap("a")).expectNext("a")
                    .then(() -> h.emitRap("b")).expectNext("b").verifyComplete();
        }

        @Test
        @DisplayName("suspended items are silently dropped")
        void suspendedItemsAreSilentlyDropped() {
            val h   = new Harness();
            val out = h.create();

            StepVerifier.create(out.take(Duration.ofMillis(500))).then(h::emitPermit).then(() -> h.emitRap("a"))
                    .expectNext("a").then(h::emitSuspend).then(() -> h.emitRap("b")).then(() -> h.emitRap("c"))
                    .verifyComplete();
        }

        @Test
        @DisplayName("items resume after suspend then permit")
        void itemsResumeAfterSuspendThenPermit() {
            val h   = new Harness();
            val out = h.create();

            StepVerifier.create(out.take(2)).then(h::emitPermit).then(() -> h.emitRap("a")).expectNext("a")
                    .then(h::emitSuspend).then(() -> h.emitRap("dropped")).then(h::emitPermit)
                    .then(() -> h.emitRap("b")).expectNext("b").verifyComplete();
        }

        @Test
        @DisplayName("per item failure errors the subscription")
        void perItemFailureErrorsTheSubscription() {
            val h           = new Harness();
            val failingPlan = mockedPlan;
            when(failingPlan.enforceDecisionConstraints(any())).thenReturn(false);
            when(failingPlan.executeStreamingOutput(any())).thenReturn(
                    new EnforcementResult<>(Maybe.of(new AccessDeniedException("Obligation failed")), true));
            h.plan = failingPlan;
            val out = h.create();

            StepVerifier.create(out).then(h::emitPermit).then(() -> h.emitRap("doomed"))
                    .expectError(AccessDeniedException.class).verify(TIMEOUT);
        }

        @Test
        @DisplayName("plan execute is invoked once per rap item while permitting")
        void planExecuteIsInvokedOncePerRapItemWhilePermitting() {
            val h   = new Harness();
            val spy = mockedPlan;
            when(spy.enforceDecisionConstraints(any())).thenReturn(false);
            when(spy.executeStreamingOutput(any()))
                    .thenAnswer(inv -> new EnforcementResult<>(Maybe.of(inv.getArgument(0)), false));
            h.plan = spy;
            val out = h.create();

            StepVerifier.create(out.take(3)).then(h::emitPermit).then(() -> h.emitRap("a")).then(() -> h.emitRap("b"))
                    .then(() -> h.emitRap("c")).expectNext("a", "b", "c").verifyComplete();

            verify(spy, times(3)).executeStreamingOutput(any());
        }

        @Test
        @DisplayName("plan execute is not invoked for suspended items")
        void planExecuteIsNotInvokedForSuspendedItems() {
            val h   = new Harness();
            val spy = mockedPlan;
            when(spy.enforceDecisionConstraints(any())).thenReturn(false);
            when(spy.executeStreamingOutput(any()))
                    .thenAnswer(inv -> new EnforcementResult<>(Maybe.of(inv.getArgument(0)), false));
            h.plan = spy;
            val out = h.create();

            StepVerifier.create(out.take(1)).then(h::emitPermit).then(() -> h.emitRap("permitted"))
                    .expectNext("permitted").then(h::emitSuspend).then(() -> h.emitRap("suspended-a"))
                    .then(() -> h.emitRap("suspended-b")).verifyComplete();

            // Only the one permitted item should have been executed.
            verify(spy, times(1)).executeStreamingOutput(any());
        }
    }

    @Nested
    @DisplayName("Lifecycle (Layer D): Reactor lifecycle propagation")
    class Lifecycle {

        @Test
        @DisplayName("rap completion propagates as subscriber completion")
        void rapCompletionPropagatesAsSubscriberCompletion() {
            val h   = new Harness();
            val out = h.create();

            StepVerifier.create(out).then(h::emitPermit).then(h::completeRap).verifyComplete();
        }

        @Test
        @DisplayName("rap error propagates as subscriber error")
        void rapErrorPropagatesAsSubscriberError() {
            val h    = new Harness();
            val out  = h.create();
            val boom = new RuntimeException("rap-boom");

            StepVerifier.create(out).then(h::emitPermit).then(() -> h.errorRap(boom))
                    .expectErrorSatisfies(e -> assertThat(e).isSameAs(boom)).verify(TIMEOUT);
        }

        @Test
        @DisplayName("pdp error propagates as subscriber error")
        void pdpErrorPropagatesAsSubscriberError() {
            val h    = new Harness();
            val out  = h.create();
            val boom = new RuntimeException("pdp-boom");

            StepVerifier.create(out).then(() -> h.errorPdp(boom))
                    .expectErrorSatisfies(e -> assertThat(e).isSameAs(boom)).verify(TIMEOUT);
        }

        @Test
        @DisplayName("pdp deny terminates subscriber with access denied exception")
        void pdpDenyTerminatesSubscriberWithAccessDeniedException() {
            val h   = new Harness();
            val out = h.create();

            StepVerifier.create(out).then(h::emitDeny).expectError(AccessDeniedException.class).verify(TIMEOUT);
        }

        @Test
        @DisplayName("empty pdp flux is treated as single deny")
        void emptyPdpFluxIsTreatedAsSingleDeny() {
            val h   = new Harness();
            val out = h.create();

            StepVerifier.create(out).then(h::completePdp).expectError(AccessDeniedException.class).verify(TIMEOUT);
        }

        @Test
        @DisplayName("when pdp completes after permit then stream terminates with error")
        void whenPdpCompletesAfterPermitThenStreamTerminatesWithError() {
            val h   = new Harness();
            val out = h.create();

            StepVerifier.create(out).then(h::emitPermit).then(h::completePdp).expectError().verify(TIMEOUT);
        }

        @Test
        @DisplayName("boundary signals are visible when signal transitions is true")
        void boundarySignalsAreVisibleWhenSignalTransitionsIsTrue() {
            val h = new Harness();
            h.signalTransitions = true;
            val out = h.create();

            // Surface the suspend boundary as an AccessDeniedException on
            // the error channel, then continue (not terminating). Use the
            // TransitionSignals helper to consume the signal cleanly.
            val          suspendCount = new AtomicInteger();
            Flux<Object> observed     = TransitionSignals.onSuspend(out, e -> suspendCount.incrementAndGet());

            StepVerifier.create(observed.take(2)).then(h::emitPermit).then(() -> h.emitRap("a")).expectNext("a")
                    .then(h::emitSuspend).then(h::emitPermit).then(() -> h.emitRap("b")).expectNext("b")
                    .verifyComplete();

            assertThat(suspendCount.get()).isEqualTo(1);
        }

        @Test
        @DisplayName("boundary signals are silent when signal transitions is false")
        void boundarySignalsAreSilentWhenSignalTransitionsIsFalse() {
            val h = new Harness();
            h.signalTransitions = false;
            val out = h.create();

            StepVerifier.create(out.take(2)).then(h::emitPermit).then(() -> h.emitRap("a")).expectNext("a")
                    .then(h::emitSuspend).then(h::emitPermit).then(() -> h.emitRap("b")).expectNext("b")
                    .verifyComplete();
        }

        @Test
        @DisplayName("when resumed then rap supplier is invoked again")
        void whenResumedThenRapSupplierIsInvokedAgain() {
            val h   = new Harness();
            val out = h.create();

            StepVerifier.create(out).then(h::emitPermit).then(h::emitSuspend).then(h::emitPermit).thenCancel()
                    .verify(TIMEOUT);

            assertThat(h.rapSupplierInvocationCount.get()).isEqualTo(2);
        }

        @Test
        @DisplayName("when equivalent permits arrive then rap supplier is invoked once")
        void whenEquivalentPermitsArriveThenRapSupplierIsInvokedOnce() {
            val h   = new Harness();
            val out = h.create();

            StepVerifier.create(out).then(h::emitPermit).then(h::emitPermit).then(h::emitPermit).thenCancel()
                    .verify(TIMEOUT);

            assertThat(h.rapSupplierInvocationCount.get()).isEqualTo(1);
        }

        @Test
        @DisplayName("cancellation disposes pdp and rap subscriptions")
        void cancellationDisposesPdpAndRapSubscriptions() {
            val h   = new Harness();
            val out = h.create();

            StepVerifier.create(out.take(1)).then(h::emitPermit).then(() -> h.emitRap("a")).expectNext("a")
                    .verifyComplete();

            // After downstream completes (via take(1)), the pipeline should
            // tear down the subscriptions. Subsequent emissions should not
            // resurrect anything. The sink can no longer push to a live
            // subscriber.
            assertThatObject(h).satisfies(actual -> assertThat(actual.pdp.currentSubscriberCount()).isZero(),
                    actual -> assertThat(actual.rap.currentSubscriberCount()).isZero());
        }

        @Test
        @DisplayName("multiple consecutive permits replan without emitting extra boundary signals")
        void multipleConsecutivePermitsReplanWithoutEmittingExtraBoundarySignals() {
            val h = new Harness();
            h.signalTransitions = true;
            val out = h.create();

            val          suspendCount = new AtomicInteger();
            Flux<Object> observed     = TransitionSignals.onSuspend(out, e -> suspendCount.incrementAndGet());

            StepVerifier.create(observed.take(2)).then(h::emitPermit).then(h::emitPermit).then(h::emitPermit)
                    .then(() -> h.emitRap("a")).expectNext("a").then(() -> h.emitRap("b")).expectNext("b")
                    .verifyComplete();

            assertThat(suspendCount.get()).isZero();
        }
    }

    @Nested
    @DisplayName("Lifecycle and error signal enforcement against the last-active Permitting plan")
    class LifecycleSignalEnforcement {

        @Test
        @DisplayName("complete and termination signals fire on rap completion")
        void completeAndTerminationSignalsFireOnRapCompletion() {
            val h    = new Harness();
            val plan = permittingPlanWithoutFailures();
            h.plan = plan;
            val out = h.create();

            StepVerifier.create(out).then(h::emitPermit).then(h::completeRap).verifyComplete();

            verify(plan, times(1)).enforceComplete();
            verify(plan, times(1)).enforceTermination();
            verify(plan, times(1)).enforceAfterTermination();
        }

        @Test
        @DisplayName("cancel signal fires when subscriber cancels")
        void cancelSignalFiresWhenSubscriberCancels() {
            val h    = new Harness();
            val plan = permittingPlanWithoutFailures();
            h.plan = plan;
            val out = h.create();

            StepVerifier.create(out.take(1)).then(h::emitPermit).then(() -> h.emitRap("a")).expectNext("a")
                    .verifyComplete();

            verify(plan, times(1)).enforceCancel();
        }

        @Test
        @DisplayName("subscription signal fires on downstream request while permitting")
        void subscriptionSignalFiresOnDownstreamRequestWhilePermitting() {
            val h    = new Harness();
            val plan = permittingPlanWithoutFailures();
            h.plan = plan;
            val out = h.create();

            StepVerifier.create(out, 0).then(h::emitPermit).thenRequest(1).then(() -> h.emitRap("a")).expectNext("a")
                    .thenCancel().verify(TIMEOUT);

            verify(plan, atLeastOnce()).enforceSubscription(anyLong());
        }

        @Test
        @DisplayName("subscription signal does not fire on downstream request while suspended")
        void subscriptionSignalDoesNotFireOnDownstreamRequestWhileSuspended() {
            val h    = new Harness();
            val plan = permittingPlanWithoutFailures();
            h.plan = plan;
            val out = h.create();

            StepVerifier.create(out, 0).then(h::emitPermit).thenRequest(1).then(() -> h.emitRap("a")).expectNext("a")
                    .then(h::emitSuspend).thenRequest(1).then(() -> h.emitRap("dropped")).thenAwait(TIMEOUT)
                    .thenCancel().verify(TIMEOUT);

            // While suspended the active plan is gone, so the stale plan's
            // subscription obligation must not be enforced. Exactly one
            // enforcement happened, for the request issued while permitting.
            verify(plan, times(1)).enforceSubscription(anyLong());
        }

        @Test
        @DisplayName("failing subscription obligation while suspended does not terminate recoverable subscription")
        void failingSubscriptionObligationWhileSuspendedDoesNotTerminateRecoverableSubscription() {
            val h    = new Harness();
            val plan = permittingPlanWithoutFailures();
            doThrow(new AccessDeniedException("subscription obligation failed")).when(plan)
                    .enforceSubscription(anyLong());
            h.plan = plan;
            val out = h.create();

            // Initial demand of 1 is requested while still Pending, before any
            // plan exists, so it is never enforced. Permit and consume an item,
            // then suspend. A request issued while suspended must not enforce the
            // stale plan's failing subscription obligation, which would otherwise
            // terminate the suspended but recoverable subscription. On resume,
            // items flow again.
            StepVerifier.create(out, 1).then(h::emitPermit).then(() -> h.emitRap("a")).expectNext("a")
                    .then(h::emitSuspend).thenRequest(1).then(h::emitPermit).then(() -> h.emitRap("b")).expectNext("b")
                    .thenRequest(1).expectError(AccessDeniedException.class).verify(TIMEOUT);
        }

        @Test
        @DisplayName("error signal handlers run on rap error and may rewrite the throwable")
        void errorSignalHandlersRunOnRapErrorAndMayRewriteTheThrowable() {
            val h      = new Harness();
            val plan   = permittingPlanWithoutFailures();
            val boom   = new RuntimeException("rap-boom");
            val mapped = new IllegalStateException("redacted");
            when(plan.enforceErrorConstraintsAsThrowable(boom)).thenReturn(mapped);
            h.plan = plan;
            val out = h.create();

            StepVerifier.create(out).then(h::emitPermit).then(() -> h.errorRap(boom))
                    .expectErrorSatisfies(e -> assertThat(e).isSameAs(mapped)).verify(TIMEOUT);

            verify(plan, times(1)).enforceErrorConstraintsAsThrowable(boom);
        }

        @Test
        @DisplayName("failing complete obligation denies access terminally")
        void failingCompleteObligationDeniesAccessTerminally() {
            val h    = new Harness();
            val plan = permittingPlanWithoutFailures();
            doThrow(new AccessDeniedException("complete obligation failed")).when(plan).enforceComplete();
            h.plan = plan;
            val out = h.create();

            StepVerifier.create(out).then(h::emitPermit).then(h::completeRap).expectError(AccessDeniedException.class)
                    .verify(TIMEOUT);
        }

        private EnforcementPlan permittingPlanWithoutFailures() {
            val plan = mockedPlan;
            when(plan.enforceDecisionConstraints(any())).thenReturn(false);
            lenient().when(plan.executeStreamingOutput(any()))
                    .thenAnswer(inv -> new EnforcementResult<>(Maybe.of(inv.getArgument(0)), false));
            return plan;
        }
    }

}
