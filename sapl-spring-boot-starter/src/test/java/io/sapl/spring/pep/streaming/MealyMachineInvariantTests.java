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

import java.util.stream.Stream;

import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.spring.pep.streaming.MealyMachine.Emission.Emit;
import io.sapl.spring.pep.streaming.MealyMachine.Emission.EmitError;
import io.sapl.spring.pep.streaming.MealyMachine.Emission.EmitTransition;
import io.sapl.spring.pep.streaming.MealyMachine.Event;
import io.sapl.spring.pep.streaming.MealyMachine.State;
import io.sapl.spring.pep.streaming.MealyMachine.State.Pending;
import io.sapl.spring.pep.streaming.MealyMachine.State.Permitting;
import io.sapl.spring.pep.streaming.MealyMachine.State.Suspended;
import io.sapl.spring.pep.streaming.MealyMachine.State.Terminated;
import io.sapl.spring.pep.streaming.MealyMachine.TransitionReason.Granted;

/**
 * Layer-2 invariants on {@link MealyMachine#step(State, Event)}.
 * <p>
 * Each test is the executable witness of a theorem proved on the formal model
 * in
 * {@code stream-pep-lean/StreamPepFsm/Properties.lean}. Test method names
 * mirror the Lean theorem names (snake_case to
 * camelCase). The Javadoc carries the Lean statement. The test body discharges
 * it by computation, by enumeration over a
 * finite quantification domain, or by replaying a fixed event sequence,
 * whichever shape Lean uses.
 * <p>
 * The Lean module groups its theorems by section (per-cell invariants first,
 * sequence invariants last). The test
 * methods follow the same order.
 */
class MealyMachineInvariantTests {

    /**
     * Lean theorem: {@code terminated_is_absorbing}
     *
     * <pre>
     * forall (e : Event), step .Terminated e = (.Terminated, [])
     * </pre>
     */
    @MethodSource("allEvents")
    @DisplayName("terminated is absorbing")
    @ParameterizedTest(name = "event = {0}")
    void terminatedIsAbsorbing(String name, Event event) {
        val step = MealyMachine.step(Terminated.INSTANCE, event);

        assertThatObject(step).satisfies(actual -> assertThat(actual.newState()).isInstanceOf(Terminated.class),
                actual -> assertThat(actual.emissions()).isEmpty());
    }

    /**
     * Lean theorem: {@code deny_universally_terminates}
     *
     * <pre>
     * forall (s : State), s != .Terminated -&gt;
     *   step s .PdpDeny = (.Terminated, [.EmitError])
     * </pre>
     */
    @MethodSource("nonTerminatedStates")
    @ParameterizedTest(name = "from {0}")
    @DisplayName("deny universally terminates")
    void denyUniversallyTerminates(String name, State source) {
        val step = MealyMachine.step(source, MealyTestSupport.pdpDeny());

        assertThatObject(step).satisfies(actual -> assertThat(actual.newState()).isInstanceOf(Terminated.class),
                actual -> assertThat(actual.emissions()).singleElement().isInstanceOf(EmitError.class));
    }

    /**
     * Lean theorem: {@code permit_universally_reaches_permitting}
     *
     * <pre>
     * forall (s : State), s != .Terminated -&gt;
     *   (step s .PdpPermit).newState = .Permitting
     * </pre>
     */
    @MethodSource("nonTerminatedStates")
    @ParameterizedTest(name = "from {0}")
    @DisplayName("permit universally reaches permitting")
    void permitUniversallyReachesPermitting(String name, State source) {
        val step = MealyMachine.step(source, MealyTestSupport.pdpPermit());

        assertThat(step.newState()).isInstanceOf(Permitting.class);
    }

    /**
     * Lean theorem: {@code suspend_universally_reaches_suspended}
     *
     * <pre>
     * forall (s : State), s != .Terminated -&gt;
     *   (step s .PdpSuspend).newState = .Suspended
     * </pre>
     */
    @MethodSource("nonTerminatedStates")
    @ParameterizedTest(name = "from {0}")
    @DisplayName("suspend universally reaches suspended")
    void suspendUniversallyReachesSuspended(String name, State source) {
        val step = MealyMachine.step(source, MealyTestSupport.pdpSuspend());

        assertThat(step.newState()).isInstanceOf(Suspended.class);
    }

    /**
     * Lean theorem: {@code lifecycle_terminators_reach_terminated}
     *
     * <pre>
     * forall (s : State) (e : Event),
     *   s != .Terminated -&gt;
     *   e = .Cancel \/ e = .RapComplete \/ e = .RapError \/ e = .PdpError -&gt;
     *   (step s e).newState = .Terminated
     * </pre>
     */
    @ParameterizedTest(name = "from {0}, event = {1}")
    @DisplayName("lifecycle terminators reach terminated")
    @MethodSource("nonTerminatedStateAndLifecycleTerminator")
    void lifecycleTerminatorsReachTerminated(String sourceName, String eventName, State source, Event event) {
        val step = MealyMachine.step(source, event);

        assertThat(step.newState()).isInstanceOf(Terminated.class);
    }

    /**
     * Lean theorem: {@code no_emit_in_suspended}
     *
     * <pre>
     * forall (o : ItemOutcome),
     *   .Emit not in (step .Suspended (.RapItem o)).emissions
     * </pre>
     */
    @MethodSource("itemOutcomes")
    @DisplayName("no emit in suspended")
    @ParameterizedTest(name = "outcome = {0}")
    void noEmitInSuspended(String outcome, Event item) {
        val step = MealyMachine.step(Suspended.INSTANCE, item);

        assertThat(step.emissions()).noneMatch(Emit.class::isInstance);
    }

    /**
     * Lean theorem: {@code no_emit_in_pending}
     *
     * <pre>
     * forall (o : ItemOutcome),
     *   .Emit not in (step .Pending (.RapItem o)).emissions
     * </pre>
     */
    @MethodSource("itemOutcomes")
    @DisplayName("no emit in pending")
    @ParameterizedTest(name = "outcome = {0}")
    void noEmitInPending(String outcome, Event item) {
        val step = MealyMachine.step(Pending.INSTANCE, item);

        assertThat(step.emissions()).noneMatch(Emit.class::isInstance);
    }

    /**
     * Lean theorem: {@code item_failure_universally_terminates}
     *
     * <pre>
     * forall (s : State), s != .Terminated -&gt;
     *   step s (.RapItem .Failed) = (.Terminated, [.EmitError])
     * </pre>
     *
     * The strict-fail-closed reading of paper Invariant 5 ("Universal
     * fulfillment-failure termination"): a per-item
     * obligation failure terminates regardless of source state.
     */
    @MethodSource("nonTerminatedStates")
    @ParameterizedTest(name = "from {0}")
    @DisplayName("item failure universally terminates")
    void itemFailureUniversallyTerminates(String name, State source) {
        val step = MealyMachine.step(source, MealyTestSupport.rapItemFailed());

        assertThatObject(step).satisfies(actual -> assertThat(actual.newState()).isInstanceOf(Terminated.class),
                actual -> assertThat(actual.emissions()).singleElement().isInstanceOf(EmitError.class));
    }

    /**
     * Lean theorem: {@code replan_is_silent}
     *
     * <pre>
     * (step .Permitting .PdpPermit).emissions = []
     * </pre>
     */
    @Test
    @DisplayName("replan is silent")
    void replanIsSilent() {
        val step = MealyMachine.step(MealyTestSupport.permitting(), MealyTestSupport.pdpPermit());

        assertThat(step.emissions()).isEmpty();
    }

    /**
     * Lean theorem: {@code re_suspend_is_silent}
     *
     * <pre>
     * (step .Suspended .PdpSuspend).emissions = []
     * </pre>
     */
    @Test
    @DisplayName("re suspend is silent")
    void reSuspendIsSilent() {
        val step = MealyMachine.step(Suspended.INSTANCE, MealyTestSupport.pdpSuspend());

        assertThat(step.emissions()).isEmpty();
    }

    /**
     * Lean theorem: {@code initial_permit_emits_boundary}
     *
     * <pre>
     * (step .Pending .PdpPermit).emissions = [.EmitTransition]
     * </pre>
     */
    @Test
    @DisplayName("initial permit emits boundary")
    void initialPermitEmitsBoundary() {
        val step = MealyMachine.step(Pending.INSTANCE, MealyTestSupport.pdpPermit());

        assertThat(step.emissions()).singleElement().isInstanceOfSatisfying(EmitTransition.class,
                emission -> assertThat(emission.reason()).isInstanceOf(Granted.class));
    }

    /**
     * Lean theorem: {@code resume_permit_emits_boundary}
     *
     * <pre>
     * (step .Suspended .PdpPermit).emissions = [.EmitTransition]
     * </pre>
     */
    @Test
    @DisplayName("resume permit emits boundary")
    void resumePermitEmitsBoundary() {
        val step = MealyMachine.step(Suspended.INSTANCE, MealyTestSupport.pdpPermit());

        assertThat(step.emissions()).singleElement().isInstanceOfSatisfying(EmitTransition.class,
                emission -> assertThat(emission.reason()).isInstanceOf(Granted.class));
    }

    /**
     * Lean theorem: {@code pending_to_suspended_emits_boundary}
     *
     * <pre>
     * (step .Pending .PdpSuspend).emissions = [.EmitTransition]
     * </pre>
     */
    @Test
    @DisplayName("pending to suspended emits boundary")
    void pendingToSuspendedEmitsBoundary() {
        val step = MealyMachine.step(Pending.INSTANCE, MealyTestSupport.pdpSuspend());

        assertThat(step.emissions()).singleElement().isInstanceOf(EmitTransition.class);
    }

    /**
     * Lean theorem: {@code permitting_to_suspended_emits_boundary}
     *
     * <pre>
     * (step .Permitting .PdpSuspend).emissions = [.EmitTransition]
     * </pre>
     */
    @Test
    @DisplayName("permitting to suspended emits boundary")
    void permittingToSuspendedEmitsBoundary() {
        val step = MealyMachine.step(MealyTestSupport.permitting(), MealyTestSupport.pdpSuspend());

        assertThat(step.emissions()).singleElement().isInstanceOf(EmitTransition.class);
    }

    /**
     * Lean theorem: {@code permit_then_failed_item_terminates}
     *
     * <pre>
     * (replay .Pending [.PdpPermit, .RapItem .Failed]).fst = .Terminated
     * </pre>
     */
    @Test
    @DisplayName("permit then failed item terminates")
    void permitThenFailedItemTerminates() {
        val afterPermit = MealyMachine.step(Pending.INSTANCE, MealyTestSupport.pdpPermit());
        val afterItem   = MealyMachine.step(afterPermit.newState(), MealyTestSupport.rapItemFailed());

        assertThat(afterItem.newState()).isInstanceOf(Terminated.class);
    }

    static Stream<Arguments> allEvents() {
        return MealyTestSupport.allEvents();
    }

    static Stream<Arguments> nonTerminatedStates() {
        return MealyTestSupport.nonTerminatedStates();
    }

    static Stream<Arguments> nonTerminatedStateAndLifecycleTerminator() {
        return MealyTestSupport.nonTerminatedStateAndLifecycleTerminator();
    }

    static Stream<Arguments> itemOutcomes() {
        return MealyTestSupport.itemOutcomes();
    }
}
