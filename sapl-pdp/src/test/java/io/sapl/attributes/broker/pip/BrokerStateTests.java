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
package io.sapl.attributes.broker.pip;

import static io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.invocation;
import static io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.invocationOf;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.VOLATILE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.attributes.broker.pip.BrokerState.Effects;
import io.sapl.attributes.broker.pip.BrokerState.GraceStart;
import io.sapl.attributes.broker.pip.BrokerState.PdpIdInInstance;
import io.sapl.attributes.broker.pip.BrokerState.SourceStart;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import lombok.val;

@DisplayName("The state of the attribute broker, one state transition at a time")
class BrokerStateTests {

    private static final AttributeFinderInvocation A = invocation("served.a");
    private static final AttributeFinderInvocation B = invocation("served.b");
    private static final AttributeFinderInvocation C = invocation("served.c");
    private static final AttributeFinderInvocation X = invocation("stored.x");
    private static final AttributeFinderInvocation Y = invocation("stored.y");

    private static final Duration   GRACE_PERIOD = Duration.ofSeconds(10);
    private static final ErrorValue OUTAGE       = Value.error("The repository under test is not available.");

    // The state never calls a listener. The tests return what a listener wants themselves.
    private static final AttributeBindingsListener LISTENER = bindings -> Set.of();

    /**
     * A state together with what its state transitions asked for. A test carries
     * out by hand what the broker would: it delivers values of sources, answers
     * subscriptions at the repository, tells its changes and runs notifications.
     */
    private static final class Driven {
        final Map<String, AttributeFinderSpecification> finders      = new HashMap<>();
        final BrokerState                               state;
        final List<SourceStart>                         started      = new ArrayList<>();
        final List<GraceStart>                          graces       = new ArrayList<>();
        final List<Subscription>                        subscribing  = new ArrayList<>();
        final List<Unsubscription>                      unsubscribed = new ArrayList<>();
        final List<Long>                                requested    = new ArrayList<>();
        private long                                    seconds;

        Driven(boolean hasRepository, AttributeFinderInvocation... servedByAnAttributeFinder) {
            state = new BrokerState(hasRepository ? VOLATILE : null,
                    invocation -> finders.get(invocation.attributeName().full()));
            for (val invocation : servedByAnAttributeFinder) {
                finders.put(invocation.attributeName().full(), attributeFinderOf(invocation));
            }
        }

        static Driven serving(AttributeFinderInvocation... servedByAnAttributeFinder) {
            return new Driven(false, servedByAnAttributeFinder);
        }

        static Driven withRepositoryServing(AttributeFinderInvocation... servedByAnAttributeFinder) {
            return new Driven(true, servedByAnAttributeFinder);
        }

        Instant now() {
            seconds++;
            return Instant.ofEpochSecond(seconds);
        }

        void carryOut(Effects effects) {
            effects.released.forEach(Driven::close);
            started.addAll(effects.start);
            graces.addAll(effects.grace);
            effects.subscribe.forEach((pdpIdInInstance, addresses) -> {
                if (!addresses.isEmpty()) {
                    subscribing.add(
                            new Subscription(effects.subscription, pdpIdInInstance.pdpId(), Set.copyOf(addresses)));
                }
            });
            effects.unsubscribe.forEach((pdpIdInInstance, addresses) -> addresses
                    .forEach(address -> unsubscribed.add(new Unsubscription(pdpIdInInstance.pdpId(), address))));
            requested.addAll(effects.notify);
        }

        private static void close(AutoCloseable released) {
            try {
                released.close();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        long open(AttributeFinderInvocation... attributeDependencies) {
            return openedBy(null, attributeDependencies);
        }

        long openedBy(@Nullable Long origin, AttributeFinderInvocation... attributeDependencies) {
            val opened = state.open("subscription", new LinkedHashSet<>(List.of(attributeDependencies)), LISTENER,
                    origin, now());
            carryOut(opened.effects());
            return opened.subscriberId();
        }

        void close(long subscriber) {
            carryOut(state.closeSubscriber(subscriber));
        }

        /** The source that was started last for an invocation key. */
        SourceStart sourceOf(AttributeFinderInvocation invocation) {
            val key = BrokerState.invocationKey(invocation);
            return started.reversed().stream().filter(start -> start.invocation().equals(key)).findFirst()
                    .orElseThrow();
        }

        void deliver(SourceStart source, Value value) {
            deliver(source, value, now());
        }

        void deliver(SourceStart source, Value value, Instant at) {
            carryOut(state.accept(source.attributeSubscriptionId(), source.generation(), value, at));
        }

        void deliver(AttributeFinderInvocation invocation, Value value) {
            deliver(sourceOf(invocation), value);
        }

        void load(AttributeFinderInvocation... servedByAnAttributeFinder) {
            for (val invocation : servedByAnAttributeFinder) {
                finders.put(invocation.attributeName().full(), attributeFinderOf(invocation));
            }
            carryOut(state.catalogChanged(now()));
        }

        void unload(AttributeFinderInvocation... servedByAnAttributeFinder) {
            for (val invocation : servedByAnAttributeFinder) {
                finders.remove(invocation.attributeName().full());
            }
            carryOut(state.catalogChanged(now()));
        }

        /** The subscription at the repository that was asked for last for the address of an invocation. */
        Subscription subscriptionOf(AttributeFinderInvocation invocation) {
            val address = AttributeAddress.fromInvocation(invocation);
            return subscribing.reversed().stream()
                    .filter(subscription -> subscription.pdpId().equals(invocation.pdpId())
                            && subscription.addresses().contains(address))
                    .findFirst().orElseThrow();
        }

        /** The repository answers the subscription of the address of an invocation. */
        void answer(AttributeFinderInvocation invocation, AttributeValue value) {
            answer(subscriptionOf(invocation), Map.of(invocation, value));
        }

        /** The repository answers a subscription with the values of several invocations. */
        void answer(Subscription subscription, Map<AttributeFinderInvocation, AttributeValue> values) {
            carryOut(state.repositoryAnswered(subscription.number(),
                    new PdpIdInInstance(VOLATILE, subscription.pdpId()), byAddress(values), now()));
        }

        /** The repository tells a change of the PDP id of the invocations. */
        void change(Map<AttributeFinderInvocation, AttributeValue> changed) {
            val pdpId = changed.keySet().iterator().next().pdpId();
            carryOut(state.repositoryChanged(new PdpIdInInstance(VOLATILE, pdpId), byAddress(changed), now()));
        }

        private static Map<AttributeAddress, AttributeValue> byAddress(
                Map<AttributeFinderInvocation, AttributeValue> values) {
            val byAddress = new LinkedHashMap<AttributeAddress, AttributeValue>();
            values.forEach((invocation, value) -> byAddress.put(AttributeAddress.fromInvocation(invocation), value));
            return byAddress;
        }

        /** Starts the first notification as the one a state transition gave the claim. */
        @Nullable
        Map<AttributeFinderInvocation, Value> start(long subscriber) {
            return valuesOf(state.startNotification(subscriber));
        }

        /** Starts the next notification as the one who runs the notifications of the subscriber. */
        @Nullable
        Map<AttributeFinderInvocation, Value> next(long subscriber) {
            return valuesOf(state.startNotification(subscriber));
        }

        /** The listener returns the attribute dependencies it wants from now on. */
        void finish(long subscriber, AttributeFinderInvocation... wanted) {
            carryOut(state.finishNotification(subscriber, new LinkedHashSet<>(List.of(wanted)), now()));
        }

        /**
         * Runs the notifications of a subscriber whose listener keeps its attribute
         * dependencies, until none is needed.
         */
        List<Map<AttributeFinderInvocation, Value>> notifications(long subscriber) {
            val notifications = new ArrayList<Map<AttributeFinderInvocation, Value>>();
            // As the broker, run the notifications only when a state transition asked for them.
            if (!requested.removeIf(requestedSubscriber -> requestedSubscriber == subscriber)) {
                return notifications;
            }
            var notification = start(subscriber);
            while (notification != null) {
                notifications.add(notification);
                carryOut(state.finishNotification(subscriber, null, now()));
                notification = next(subscriber);
            }
            return notifications;
        }

        private static @Nullable Map<AttributeFinderInvocation, Value> valuesOf(
                BrokerState.@Nullable Notification notification) {
            if (notification == null) {
                return null;
            }
            val values = new HashMap<AttributeFinderInvocation, Value>();
            notification.bindings().forEach((invocation, binding) -> values.put(invocation, binding.value()));
            return values;
        }

        private static AttributeFinderSpecification attributeFinderOf(AttributeFinderInvocation invocation) {
            val name      = invocation.attributeName().full();
            val separator = name.lastIndexOf('.');
            return new AttributeFinderSpecification(name.substring(0, separator), name.substring(separator + 1), true,
                    List.of(), null, ignored -> null);
        }
    }

    static AttributeFinderInvocation fresh(AttributeFinderInvocation invocation) {
        val options = invocation.options();
        return new AttributeFinderInvocation(invocation.pdpId(), invocation.attributeName(), invocation.entity(),
                invocation.arguments(),
                new AttributeOptions(options.initialTimeOut(), options.pollInterval(), options.backoff(),
                        options.gracePeriod(), options.retries(), true),
                invocation.ctx(), invocation.attributeRepository());
    }

    /** The invocation, read from the attribute repository instance of the given name. */
    static AttributeFinderInvocation readFrom(String attributeRepository, AttributeFinderInvocation invocation) {
        return new AttributeFinderInvocation(invocation.pdpId(), invocation.attributeName(), invocation.entity(),
                invocation.arguments(), invocation.options(), invocation.ctx(), attributeRepository);
    }

    private static Value value(String text) {
        return Value.of(text);
    }

    private static AttributeValue present(String text) {
        return new Present(value(text));
    }

    /** A subscription at the repository: its number, its PDP id and the addresses it subscribes. */
    private record Subscription(long number, String pdpId, Set<AttributeAddress> addresses) {}

    /** An address whose subscription at the repository was taken back under a PDP id. */
    private record Unsubscription(String pdpId, AttributeAddress address) {}

    private static Unsubscription unsubscriptionOf(AttributeFinderInvocation invocation) {
        return new Unsubscription(invocation.pdpId(), AttributeAddress.fromInvocation(invocation));
    }

    @Nested
    @DisplayName("when a subscriber is notified")
    class Notifications {

        @Test
        @DisplayName("first attribute bindings are collected: no notification while one attribute dependency is unbound, exactly one once all are bound")
        void whenAttributeDependenciesGetTheirFirstBindingsThenOneNotificationCarriesAllOfThem() {
            val driven     = Driven.serving(A, B, C);
            val subscriber = driven.open(A, B, C);
            driven.deliver(A, value("a1"));
            driven.deliver(B, value("b1"));
            val beforeTheLast = driven.notifications(subscriber);
            driven.deliver(C, value("c1"));
            assertThat(beforeTheLast).isEmpty();
            assertThat(driven.notifications(subscriber))
                    .containsExactly(Map.of(A, value("a1"), B, value("b1"), C, value("c1")));
        }

        @Test
        @DisplayName("a first value that changes while others are unbound is delivered with its latest value")
        void whenAFirstValueChangesBeforeAllAreBoundThenTheNotificationCarriesTheLatest() {
            val driven     = Driven.serving(A, B);
            val subscriber = driven.open(A, B);
            driven.deliver(A, value("a1"));
            driven.deliver(A, value("a2"));
            driven.deliver(B, value("b1"));
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(A, value("a2"), B, value("b1")));
        }

        @Test
        @DisplayName("an update of a delivered attribute binding does not wait for an attribute dependency that is still unbound")
        void whenADeliveredBindingChangesWhileANewDependencyIsUnboundThenTheNotificationComesWithoutIt() {
            val driven     = Driven.serving(A, B);
            val subscriber = driven.open(A);
            driven.deliver(A, value("a1"));
            driven.start(subscriber);
            driven.finish(subscriber, A, B);
            val whileTheNewOneIsUnbound = driven.next(subscriber);
            driven.deliver(A, value("a2"));
            assertThat(whileTheNewOneIsUnbound).isNull();
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(A, value("a2")));
        }

        @Test
        @DisplayName("an attribute binding with an equal value and an equal timestamp is an update")
        void whenAnEqualValueIsBoundAgainAtTheSameTimeThenThatIsAnUpdate() {
            val driven     = Driven.serving(A);
            val subscriber = driven.open(A);
            val at         = driven.now();
            driven.deliver(driven.sourceOf(A), value("a1"), at);
            val first = driven.notifications(subscriber);
            driven.deliver(driven.sourceOf(A), value("a1"), at);
            assertThat(first).containsExactly(Map.of(A, value("a1")));
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(A, value("a1")));
        }

        @Test
        @DisplayName("two subscribers share an attribute subscription: the one that knows its binding is notified of an update, the one that still collects is not")
        void whenASharedBindingChangesThenOnlyTheSubscriberThatKnowsItIsNotified() {
            val driven     = Driven.serving(A, B);
            val knowing    = driven.open(A);
            val collecting = driven.open(A, B);
            driven.deliver(A, value("a1"));
            driven.notifications(knowing);
            driven.deliver(A, value("a2"));
            assertThat(driven.notifications(knowing)).containsExactly(Map.of(A, value("a2")));
            assertThat(driven.notifications(collecting)).isEmpty();
        }

        @Test
        @DisplayName("an attribute dependency a listener adds that is bound already leads to a further notification at once")
        void whenAListenerAddsABoundDependencyThenAFurtherNotificationCarriesIt() {
            val driven = Driven.serving(A, B);
            driven.open(B);
            driven.deliver(B, value("b1"));
            val subscriber = driven.open(A);
            driven.deliver(A, value("a1"));
            val first = driven.start(subscriber);
            driven.finish(subscriber, A, B);
            assertThat(first).isEqualTo(Map.of(A, value("a1")));
            assertThat(driven.next(subscriber)).isEqualTo(Map.of(A, value("a1"), B, value("b1")));
        }

        @Test
        @DisplayName("an attribute dependency a listener drops leads to no further notification, also when it has just changed")
        void whenAListenerDropsADependencyThatChangedThenNoFurtherNotificationFollows() {
            val driven     = Driven.serving(A, B);
            val subscriber = driven.open(A, B);
            driven.deliver(A, value("a1"));
            driven.deliver(B, value("b1"));
            driven.start(subscriber);
            driven.deliver(B, value("b2"));
            driven.finish(subscriber, A);
            assertThat(driven.next(subscriber)).isNull();
        }

        @Test
        @DisplayName("the notifications of a subscriber never overlap: while one runs, nobody else is asked to run one")
        void whenANotificationRunsThenNobodyElseIsAskedToRunOne() {
            val driven     = Driven.serving(A);
            val subscriber = driven.open(A);
            driven.deliver(A, value("a1"));
            driven.deliver(A, value("a2"));
            val running = driven.start(subscriber);
            driven.deliver(A, value("a3"));
            assertThat(running).isEqualTo(Map.of(A, value("a2")));
            // Only the first state transition asked for a runner. The later ones found it asked for or running.
            assertThat(driven.requested).containsExactly(subscriber);
        }

        @Test
        @DisplayName("of the values that arrive while a notification runs only the latest is delivered, in one further notification")
        void whenSeveralValuesArriveWhileANotificationRunsThenOneFurtherNotificationCarriesTheLatest() {
            val driven     = Driven.serving(A);
            val subscriber = driven.open(A);
            driven.deliver(A, value("a1"));
            driven.start(subscriber);
            driven.deliver(A, value("a2"));
            driven.deliver(A, value("a3"));
            driven.deliver(A, value("a4"));
            driven.finish(subscriber, A);
            assertThat(driven.next(subscriber)).isEqualTo(Map.of(A, value("a4")));
            driven.finish(subscriber, A);
            assertThat(driven.next(subscriber)).isNull();
        }

        @Test
        @DisplayName("of the first values of an added attribute dependency that arrive while a notification runs only the latest is delivered")
        void whenFirstValuesOfAnAddedDependencyArriveWhileANotificationRunsThenTheLatestIsDelivered() {
            val driven     = Driven.serving(A, B);
            val subscriber = driven.open(A);
            driven.deliver(A, value("a1"));
            driven.start(subscriber);
            driven.finish(subscriber, A, B);
            driven.deliver(A, value("a2"));
            val running = driven.next(subscriber);
            driven.deliver(B, value("b1"));
            driven.deliver(B, value("b2"));
            driven.finish(subscriber, A, B);
            assertThat(running).isEqualTo(Map.of(A, value("a2")));
            assertThat(driven.next(subscriber)).isEqualTo(Map.of(A, value("a2"), B, value("b2")));
        }

        @MethodSource
        @ParameterizedTest(name = "the listener returns {0}")
        @DisplayName("a listener that breaks its contract and returns no attribute dependencies changes none")
        void whenAListenerReturnsNoAttributeDependenciesThenTheyStayAsTheyAre(String returned,
                @Nullable Set<AttributeFinderInvocation> wanted) {
            val driven     = Driven.serving(A, B);
            val subscriber = driven.open(A, B);
            driven.deliver(A, value("a1"));
            driven.deliver(B, value("b1"));
            driven.start(subscriber);
            driven.carryOut(driven.state.finishNotification(subscriber, wanted, driven.now()));
            driven.deliver(B, value("b2"));
            assertThat(driven.next(subscriber)).as(returned).isEqualTo(Map.of(A, value("a1"), B, value("b2")));
        }

        static Stream<Arguments> whenAListenerReturnsNoAttributeDependenciesThenTheyStayAsTheyAre() {
            return Stream.of(arguments("nothing", null), arguments("an empty set", Set.of()));
        }

        @Test
        @DisplayName("a subscriber that is closed gets no notification any more, also one that was asked for already")
        void whenASubscriberIsClosedThenARequestedNotificationDoesNotStart() {
            val driven     = Driven.serving(A);
            val subscriber = driven.open(A);
            driven.deliver(A, value("a1"));
            driven.close(subscriber);
            assertThat(driven.requested).containsExactly(subscriber);
            assertThat(driven.start(subscriber)).isNull();
        }
    }

    @Nested
    @DisplayName("when the attribute repository answers and tells its changes")
    class RepositoryChanges {

        @Test
        @DisplayName("the addresses one state transition needs are subscribed in one subscription, and its answer binds them together")
        void whenOneStateTransitionNeedsTwoAddressesThenOneSubscriptionBindsBoth() {
            val driven     = Driven.withRepositoryServing();
            val subscriber = driven.open(X, Y);
            driven.answer(driven.subscriptionOf(X), Map.of(X, present("x1"), Y, present("y1")));
            assertThat(driven.subscribing).singleElement()
                    .satisfies(subscription -> assertThat(subscription.addresses()).containsExactlyInAnyOrder(
                            AttributeAddress.fromInvocation(X), AttributeAddress.fromInvocation(Y)));
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(X, value("x1"), Y, value("y1")));
        }

        @Test
        @DisplayName("the addresses of one change are bound in one state transition: a notification carries all of them")
        void whenAChangeHasTwoAddressesThenANotificationCarriesBoth() {
            val driven     = Driven.withRepositoryServing();
            val subscriber = driven.open(X, Y);
            driven.answer(driven.subscriptionOf(X), Map.of(X, present("x1"), Y, present("y1")));
            val first = driven.notifications(subscriber);
            driven.change(Map.of(X, present("x2"), Y, present("y2")));
            assertThat(first).containsExactly(Map.of(X, value("x1"), Y, value("y1")));
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(X, value("x2"), Y, value("y2")));
        }

        @Test
        @DisplayName("a change of an address whose answer is still to come is left out, and the answer binds it")
        void whenAChangeArrivesBeforeTheAnswerThenTheAnswerCounts() {
            val driven     = Driven.withRepositoryServing();
            val subscriber = driven.open(X);
            driven.change(Map.of(X, present("before")));
            val beforeTheAnswer = driven.notifications(subscriber);
            driven.answer(X, present("answered"));
            assertThat(beforeTheAnswer).isEmpty();
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(X, value("answered")));
        }

        @Test
        @DisplayName("the answer to a subscription that was taken back and made again is left out: only the answer to the latest one counts")
        void whenAnAddressIsSubscribedAgainThenOnlyTheLatestAnswerCounts() {
            val driven = Driven.withRepositoryServing();
            driven.close(driven.open(X));
            val earlier    = driven.subscriptionOf(X);
            val subscriber = driven.open(X);
            driven.answer(earlier, Map.of(X, present("earlier")));
            val afterTheEarlierAnswer = driven.notifications(subscriber);
            driven.answer(X, present("latest"));
            assertThat(driven.unsubscribed).containsExactly(unsubscriptionOf(X));
            assertThat(afterTheEarlierAnswer).isEmpty();
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(X, value("latest")));
        }

        @Test
        @DisplayName("an attribute subscription that needs an address answered already is bound at once, without a further subscription")
        void whenAnAddressIsAnsweredAlreadyThenANewAttributeSubscriptionIsBoundAtOnce() {
            val driven       = Driven.withRepositoryServing();
            val otherOptions = invocation("stored.x", GRACE_PERIOD);
            driven.open(X);
            driven.answer(X, present("x1"));
            val subscriber = driven.open(otherOptions);
            assertThat(driven.subscribing).hasSize(1);
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(otherOptions, value("x1")));
        }

        @Test
        @DisplayName("what the repository answered carries the time it arrived at the broker")
        void whenTheRepositoryAnswersThenTheBindingCarriesTheTimeItArrived() {
            val driven     = Driven.withRepositoryServing();
            val subscriber = driven.open(X);
            val answeredAt = driven.now();
            driven.carryOut(driven.state.repositoryAnswered(driven.subscriptionOf(X).number(),
                    new PdpIdInInstance(VOLATILE, X.pdpId()), Map.of(AttributeAddress.fromInvocation(X), present("x1")),
                    answeredAt));
            assertThat(driven.state.startNotification(subscriber)).isNotNull()
                    .extracting(BrokerState.Notification::bindings)
                    .isEqualTo(Map.of(X, new AttributeBinding(value("x1"), answeredAt)));
        }

        @Test
        @DisplayName("an address the repository cannot serve is an error until the repository tells a value again")
        void whenAnAddressIsUnavailableThenItIsAnErrorUntilTheRepositoryTellsAValue() {
            val driven     = Driven.withRepositoryServing();
            val subscriber = driven.open(X, Y);
            driven.answer(driven.subscriptionOf(X), Map.of(X, present("x1"), Y, present("y1")));
            driven.notifications(subscriber);
            driven.change(Map.of(X, new Unavailable(OUTAGE), Y, new Unavailable(OUTAGE)));
            val duringTheOutage = driven.notifications(subscriber);
            driven.change(Map.of(X, present("x1"), Y, present("y1")));
            assertThat(duringTheOutage).containsExactly(Map.of(X, OUTAGE, Y, OUTAGE));
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(X, value("x1"), Y, value("y1")));
        }

        @Test
        @DisplayName("a value the policy sees as unchanged is no new binding: an absent value and an explicit undefined are the same")
        void whenTheValueForThePolicyIsUnchangedThenThereIsNoNotification() {
            val driven     = Driven.withRepositoryServing();
            val subscriber = driven.open(X);
            driven.answer(X, AttributeValue.ABSENT);
            val first = driven.notifications(subscriber);
            driven.change(Map.of(X, new Present(Value.UNDEFINED)));
            driven.change(Map.of(X, AttributeValue.ABSENT));
            assertThat(first).containsExactly(Map.of(X, Value.UNDEFINED));
            assertThat(driven.notifications(subscriber)).isEmpty();
        }

        @Test
        @DisplayName("a change of an address binds every attribute subscription of that address, also those whose invocations differ in their options")
        void whenAnAddressServesInvocationsWithDifferentOptionsThenAChangeBindsAllOfThem() {
            val driven       = Driven.withRepositoryServing();
            val otherOptions = invocation("stored.x", GRACE_PERIOD);
            val subscriber   = driven.open(X, otherOptions);
            driven.answer(X, AttributeValue.ABSENT);
            driven.notifications(subscriber);
            driven.change(Map.of(X, present("x1")));
            assertThat(driven.notifications(subscriber))
                    .containsExactly(Map.of(X, value("x1"), otherOptions, value("x1")));
        }

        @Test
        @DisplayName("changes reach an idle subscriber one by one")
        void whenChangesArriveThenAnIdleSubscriberSeesEachOfThem() {
            val driven     = Driven.withRepositoryServing();
            val subscriber = driven.open(X);
            driven.answer(X, present("x0"));
            driven.notifications(subscriber);
            driven.change(Map.of(X, present("first")));
            val afterTheFirst = driven.notifications(subscriber);
            driven.change(Map.of(X, present("second")));
            assertThat(afterTheFirst).containsExactly(Map.of(X, value("first")));
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(X, value("second")));
        }

        @Test
        @DisplayName("changes that arrive while a notification runs reach a busy subscriber as one further notification with the latest")
        void whenChangesArriveWhileANotificationRunsThenABusySubscriberSeesOnlyTheLatest() {
            val driven     = Driven.withRepositoryServing();
            val subscriber = driven.open(X);
            driven.answer(X, present("x0"));
            driven.start(subscriber);
            driven.change(Map.of(X, present("first")));
            driven.change(Map.of(X, present("second")));
            driven.finish(subscriber, X);
            assertThat(driven.next(subscriber)).isEqualTo(Map.of(X, value("second")));
            driven.finish(subscriber, X);
            assertThat(driven.next(subscriber)).isNull();
        }
    }

    @Nested
    @DisplayName("when invocations share an attribute subscription")
    class Sharing {

        @Test
        @DisplayName("two subscribers with the same invocation key share one attribute subscription, and its attribute finder is called once")
        void whenTwoSubscribersDependOnTheSameKeyThenOneSourceIsStarted() {
            val driven = Driven.serving(A);
            driven.open(A);
            driven.open(A);
            assertThat(driven.started).hasSize(1);
            assertThat(driven.state.attributeSubscriptionCount()).isEqualTo(1);
        }

        @Test
        @DisplayName("an invocation that asks for a fresh attribute subscription gets a new source, and a later one that does not ask for it shares one")
        void whenAnInvocationIsFreshThenItGetsANewSourceAndALaterOneSharesOne() {
            val driven = Driven.serving(A);
            driven.open(A);
            driven.open(fresh(A));
            val afterFresh = driven.started.size();
            driven.open(A);
            assertThat(afterFresh).isEqualTo(2);
            assertThat(driven.started).hasSize(2);
        }

        @Test
        @DisplayName("invocations that differ only in the attribute repository instance they name share no attribute subscription")
        void whenInvocationsNameDifferentAttributeRepositoriesThenEachGetsItsOwnSource() {
            val driven = Driven.serving(A);
            driven.open(readFrom("redis", A));
            driven.open(readFrom("volatile", A));
            driven.open(A);
            assertThat(driven.started).hasSize(3);
        }

        @Test
        @DisplayName("an invocation that names an attribute repository instance and asks for a fresh attribute subscription is shared by a later one that names the same instance")
        void whenAFreshInvocationNamesAnAttributeRepositoryThenALaterOneOfThatInstanceSharesIt() {
            val driven = Driven.serving(A);
            driven.open(fresh(readFrom("redis", A)));
            driven.open(readFrom("redis", A));
            assertThat(driven.started).hasSize(1);
        }

        @Test
        @DisplayName("a subscriber that depends on a key both fresh and not fresh gets one new source and sees one attribute binding for both")
        void whenASubscriberDependsOnAKeyFreshAndNotFreshThenOneNewSourceServesBoth() {
            val driven     = Driven.serving(A);
            val subscriber = driven.open(A, fresh(A));
            driven.deliver(A, value("a1"));
            assertThat(driven.started).hasSize(1);
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(A, value("a1"), fresh(A), value("a1")));
        }

        @Test
        @DisplayName("a subscriber that depends on a key both fresh and not fresh shares its own new source, not the one of an earlier subscriber")
        void whenAKeyIsServedAlreadyThenTheSubscriberSharesItsOwnFreshSource() {
            val driven  = Driven.serving(A);
            val earlier = driven.open(A);
            driven.open(A, fresh(A));
            val withBoth = driven.state.attributeSubscriptionCount();
            driven.close(earlier);
            assertThat(withBoth).isEqualTo(2);
            // Had the invocation without fresh shared the earlier source, that one would still be needed.
            assertThat(driven.state.attributeSubscriptionCount()).isEqualTo(1);
        }

        @Test
        @DisplayName("at the attribute repository fresh has no meaning: every invocation with the same key shares one attribute subscription")
        void whenTheRepositoryServesAKeyThenFreshSharesTheAttributeSubscription() {
            val driven = Driven.withRepositoryServing();
            driven.open(X);
            driven.open(fresh(X));
            assertThat(driven.subscribing).hasSize(1);
            assertThat(driven.state.attributeSubscriptionCount()).isEqualTo(1);
        }

        @Test
        @DisplayName("when the last subscriber leaves, the grace period begins, and a subscriber that comes within it takes the attribute subscription up again")
        void whenASubscriberComesWithinTheGracePeriodThenTheSourceIsKept() {
            val driven    = Driven.serving(A);
            val withGrace = invocation("served.a", GRACE_PERIOD);
            driven.close(driven.open(withGrace));
            val grace = driven.graces.getFirst();
            driven.open(withGrace);
            assertThat(grace.period()).isEqualTo(GRACE_PERIOD);
            assertThat(grace.running().isReleased()).isTrue();
            assertThat(driven.started).hasSize(1);
            assertThat(driven.sourceOf(withGrace).running().isReleased()).isFalse();
        }

        @Test
        @DisplayName("when the grace period ends, the source is released, and the end of an earlier grace period that was taken back changes nothing")
        void whenTheGracePeriodEndsThenTheSourceIsReleased() {
            val driven    = Driven.serving(A);
            val withGrace = invocation("served.a", GRACE_PERIOD);
            driven.close(driven.open(withGrace));
            val takenBack = driven.graces.getFirst();
            driven.close(driven.open(withGrace));
            val current = driven.graces.getLast();
            driven.carryOut(driven.state.graceElapsed(takenBack.attributeSubscriptionId(), takenBack.timer()));
            val afterTheEarlierOne = driven.sourceOf(withGrace).running().isReleased();
            driven.carryOut(driven.state.graceElapsed(current.attributeSubscriptionId(), current.timer()));
            assertThat(afterTheEarlierOne).isFalse();
            assertThat(driven.sourceOf(withGrace).running().isReleased()).isTrue();
            assertThat(driven.state.attributeSubscriptionCount()).isZero();
        }

        @Test
        @DisplayName("without a grace period the source is released as soon as nobody depends on it")
        void whenThereIsNoGracePeriodThenTheSourceIsReleasedAtOnce() {
            val driven = Driven.serving(A);
            driven.close(driven.open(A));
            assertThat(driven.graces).isEmpty();
            assertThat(driven.sourceOf(A).running().isReleased()).isTrue();
        }

        @Test
        @DisplayName("an attribute subscription nobody depends on is released at once while another one serves the same key")
        void whenAnotherAttributeSubscriptionServesTheKeyThenThereIsNoGracePeriod() {
            val driven    = Driven.serving(A);
            val withGrace = invocation("served.a", GRACE_PERIOD);
            driven.open(withGrace);
            driven.close(driven.open(fresh(withGrace)));
            assertThat(driven.graces).isEmpty();
            assertThat(driven.state.attributeSubscriptionCount()).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("when the source of an attribute subscription changes")
    class ChangeOfSource {

        @Test
        @DisplayName("an attribute finder that is loaded takes over from the repository: the address is unsubscribed and the last binding stays until the finder delivers")
        void whenAnAttributeFinderIsLoadedThenItTakesOverAndTheLastBindingStays() {
            val driven     = Driven.withRepositoryServing();
            val subscriber = driven.open(A);
            driven.answer(A, present("stored"));
            driven.notifications(subscriber);
            driven.load(A);
            val afterLoading = driven.notifications(subscriber);
            driven.deliver(A, value("found"));
            assertThat(driven.unsubscribed).containsExactly(unsubscriptionOf(A));
            assertThat(driven.sourceOf(A).retained()).isTrue();
            assertThat(afterLoading).isEmpty();
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(A, value("found")));
        }

        @Test
        @DisplayName("an attribute finder that is loaded for invocations the repository serves together gives every fresh invocation a source of its own, and the last binding stays for each")
        void whenAnAttributeFinderIsLoadedThenEveryFreshInvocationGetsASourceOfItsOwn() {
            val driven      = Driven.withRepositoryServing();
            val firstFresh  = driven.open(fresh(X));
            val secondFresh = driven.open(fresh(X));
            val plain       = driven.open(X);
            driven.answer(X, present("stored"));
            List.of(firstFresh, secondFresh, plain).forEach(driven::notifications);
            driven.load(X);
            // As at the opening of a subscriber, the invocation that does not ask for fresh shares a fresh source.
            assertThat(driven.started).hasSize(2).allSatisfy(start -> assertThat(start.retained()).isTrue());
            assertThat(driven.state.attributeSubscriptionCount()).isEqualTo(2);
            assertThat(List.of(firstFresh, secondFresh, plain))
                    .allSatisfy(subscriber -> assertThat(driven.notifications(subscriber)).isEmpty());
        }

        @Test
        @DisplayName("an attribute finder that is unloaded lets its fresh invocations share one attribute subscription at the repository")
        void whenAnAttributeFinderIsUnloadedThenFreshInvocationsShareOneAttributeSubscriptionAtTheRepository() {
            val driven      = Driven.withRepositoryServing(X);
            val firstFresh  = driven.open(fresh(X));
            val secondFresh = driven.open(fresh(X));
            val withFinders = driven.state.attributeSubscriptionCount();
            driven.unload(X);
            driven.answer(X, present("stored"));
            assertThat(withFinders).isEqualTo(2);
            assertThat(driven.state.attributeSubscriptionCount()).isEqualTo(1);
            assertThat(driven.subscribing).hasSize(1);
            assertThat(List.of(firstFresh, secondFresh))
                    .allSatisfy(subscriber -> assertThat(driven.notifications(subscriber))
                            .containsExactly(Map.of(fresh(X), value("stored"))));
        }

        @Test
        @DisplayName("an attribute whose attribute finder could not be connected is taken over by the repository once that finder is unloaded")
        void whenAnAttributeFinderThatCouldNotBeConnectedIsUnloadedThenTheRepositoryTakesOver() {
            val driven     = Driven.withRepositoryServing(A);
            val subscriber = driven.open(A);
            val source     = driven.sourceOf(A);
            driven.carryOut(driven.state.sourceFailed(source.attributeSubscriptionId(), source.generation(), OUTAGE,
                    driven.now()));
            driven.notifications(subscriber);
            driven.unload(A);
            driven.answer(A, present("stored"));
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(A, value("stored")));
        }

        @Test
        @DisplayName("an attribute the repository takes over again is never captured with its old value beside a newer value of one transaction")
        void whenTheRepositoryTakesOverAgainThenTheOldValueIsNotCapturedBesideANewerOne() {
            val driven     = Driven.withRepositoryServing();
            val subscriber = driven.open(A, X);
            driven.answer(driven.subscriptionOf(X), Map.of(A, present("false"), X, present("false")));
            driven.notifications(subscriber);
            driven.load(A);
            driven.unload(A);
            // One transaction set both to true. Its change arrives before the answer to the new subscription of A.
            driven.change(Map.of(A, present("true"), X, present("true")));
            val beforeTheAnswer = driven.notifications(subscriber);
            driven.answer(A, present("true"));
            assertThat(beforeTheAnswer).isEmpty();
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(A, value("true"), X, value("true")));
        }

        @Test
        @DisplayName("a value of a source that was replaced changes nothing")
        void whenAReplacedSourceDeliversThenItsValueIsIgnored() {
            val driven     = Driven.serving(A);
            val subscriber = driven.open(A);
            val replaced   = driven.sourceOf(A);
            driven.deliver(replaced, value("a1"));
            driven.notifications(subscriber);
            driven.load(A);
            driven.deliver(replaced, value("late"));
            assertThat(replaced.running().isReleased()).isTrue();
            assertThat(driven.notifications(subscriber)).isEmpty();
        }

        @Test
        @DisplayName("an attribute finder that is replaced by one of the same shape hands over: a new source is started and the last binding stays")
        void whenAnAttributeFinderIsReplacedThenANewSourceIsStartedAndTheLastBindingStays() {
            val driven     = Driven.serving(A);
            val subscriber = driven.open(A);
            driven.deliver(A, value("old"));
            driven.notifications(subscriber);
            driven.load(A);
            val afterTheChange = driven.notifications(subscriber);
            driven.deliver(A, value("new"));
            assertThat(driven.started).hasSize(2);
            assertThat(driven.sourceOf(A).retained()).isTrue();
            assertThat(afterTheChange).isEmpty();
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(A, value("new")));
        }

        @Test
        @DisplayName("an invocation whose attribute finder is gone is served by the repository")
        void whenAnAttributeFinderIsGoneThenTheRepositoryTakesOver() {
            val driven     = Driven.withRepositoryServing(A);
            val subscriber = driven.open(A);
            driven.deliver(A, value("found"));
            driven.notifications(subscriber);
            driven.unload(A);
            driven.answer(A, present("stored"));
            assertThat(driven.started.getFirst().running().isReleased()).isTrue();
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(A, value("stored")));
        }

        @Test
        @DisplayName("an invocation whose attribute finder is gone is undefined when there is no repository")
        void whenAnAttributeFinderIsGoneWithoutARepositoryThenTheAttributeIsUndefined() {
            val driven     = Driven.serving(A);
            val subscriber = driven.open(A);
            driven.deliver(A, value("found"));
            driven.notifications(subscriber);
            driven.unload(A);
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(A, Value.UNDEFINED));
        }

        @Test
        @DisplayName("a change of the catalog that leaves the attribute finder of an invocation in place changes nothing for it")
        void whenAnotherAttributeFinderIsLoadedThenAnAttributeSubscriptionKeepsItsSource() {
            val driven     = Driven.withRepositoryServing(A);
            val subscriber = driven.open(A, X);
            driven.deliver(A, value("found"));
            driven.answer(X, present("stored"));
            driven.notifications(subscriber);
            driven.load(B);
            assertThat(driven.started).hasSize(1);
            assertThat(driven.unsubscribed).isEmpty();
            assertThat(driven.sourceOf(A).running().isReleased()).isFalse();
            assertThat(driven.notifications(subscriber)).isEmpty();
        }

        @Test
        @DisplayName("an answer that arrives once an attribute finder has taken over is not bound")
        void whenTheAnswerArrivesAfterAnAttributeFinderTookOverThenItIsNotBound() {
            val driven       = Driven.withRepositoryServing();
            val subscriber   = driven.open(A);
            val subscription = driven.subscriptionOf(A);
            driven.load(A);
            driven.answer(subscription, Map.of(A, present("stored")));
            driven.deliver(A, value("found"));
            assertThat(driven.notifications(subscriber)).containsExactly(Map.of(A, value("found")));
        }

        @Test
        @DisplayName("closing the broker releases every source, every grace period and every address, and what arrives later changes nothing")
        void whenTheBrokerIsClosedThenEverythingIsReleasedAndNothingIsAcceptedAnyMore() {
            val driven    = Driven.withRepositoryServing(A, B);
            val withGrace = invocation("served.b", GRACE_PERIOD);
            driven.open(A, X);
            driven.answer(X, present("x1"));
            driven.close(driven.open(withGrace));
            val source = driven.sourceOf(A);
            driven.carryOut(driven.state.close());
            driven.deliver(source, value("late"));
            driven.change(Map.of(X, present("late")));
            assertThat(source.running().isReleased()).isTrue();
            assertThat(driven.sourceOf(withGrace).running().isReleased()).isTrue();
            assertThat(driven.graces.getFirst().running().isReleased()).isTrue();
            assertThat(driven.unsubscribed).containsExactly(unsubscriptionOf(X));
            assertThat(driven.state.attributeSubscriptionCount()).isZero();
            assertThatThrownBy(() -> driven.open(A)).isInstanceOf(IllegalStateException.class)
                    .hasMessage(BrokerState.ERROR_BROKER_CLOSED);
        }
    }

    @Nested
    @DisplayName("when two PDP ids need the same address of the attribute repository")
    class TwoPdpIdsWithTheSameAddress {

        private static final AttributeFinderInvocation ALPHA   = invocationOf("alpha");
        private static final AttributeFinderInvocation BETA    = invocationOf("beta");
        private static final AttributeAddress          ADDRESS = AttributeAddress.fromInvocation(ALPHA);

        @Test
        @DisplayName("the invocations of both PDP ids have the same address")
        void whenInvocationsDifferOnlyInPdpIdThenTheirAddressIsTheSame() {
            assertThat(AttributeAddress.fromInvocation(BETA)).isEqualTo(ADDRESS);
        }

        @Test
        @DisplayName("the address is subscribed once under each PDP id")
        void whenBothPdpIdsNeedTheAddressThenItIsSubscribedUnderEach() {
            val driven = Driven.withRepositoryServing();
            driven.open(ALPHA);
            driven.open(BETA);
            assertThat(driven.subscribing).extracting(Subscription::pdpId, Subscription::addresses)
                    .containsExactly(tuple("alpha", Set.of(ADDRESS)), tuple("beta", Set.of(ADDRESS)));
        }

        @Test
        @DisplayName("one state transition that needs the address under both PDP ids subscribes it under each")
        void whenOneStateTransitionNeedsTheAddressUnderBothPdpIdsThenItIsSubscribedUnderEach() {
            val driven = Driven.withRepositoryServing();
            driven.open(ALPHA, BETA);
            assertThat(driven.subscribing).extracting(Subscription::pdpId, Subscription::addresses)
                    .containsExactlyInAnyOrder(tuple("alpha", Set.of(ADDRESS)), tuple("beta", Set.of(ADDRESS)));
        }

        @Test
        @DisplayName("the answer under one PDP id binds nothing under the other")
        void whenTheRepositoryAnswersUnderOnePdpIdThenTheOtherIsNotBound() {
            val driven = Driven.withRepositoryServing();
            val alpha  = driven.open(ALPHA);
            val beta   = driven.open(BETA);
            driven.answer(ALPHA, present("of alpha"));
            val betaAfterTheAnswerOfAlpha = driven.notifications(beta);
            driven.answer(BETA, present("of beta"));
            assertThat(betaAfterTheAnswerOfAlpha).isEmpty();
            assertThat(driven.notifications(alpha)).containsExactly(Map.of(ALPHA, value("of alpha")));
            assertThat(driven.notifications(beta)).containsExactly(Map.of(BETA, value("of beta")));
        }

        @Test
        @DisplayName("a change under one PDP id binds nothing under the other")
        void whenTheRepositoryTellsAChangeUnderOnePdpIdThenTheOtherIsNotBound() {
            val driven = Driven.withRepositoryServing();
            val alpha  = driven.open(ALPHA);
            val beta   = driven.open(BETA);
            driven.answer(ALPHA, present("of alpha"));
            driven.answer(BETA, present("of beta"));
            driven.notifications(alpha);
            driven.notifications(beta);
            driven.change(Map.of(ALPHA, present("changed")));
            assertThat(driven.notifications(beta)).isEmpty();
            assertThat(driven.notifications(alpha)).containsExactly(Map.of(ALPHA, value("changed")));
        }

        @Test
        @DisplayName("letting go of the address under one PDP id takes back only its subscription, the other keeps its changes")
        void whenOnePdpIdLetsGoOfTheAddressThenTheOtherKeepsItsSubscription() {
            val driven = Driven.withRepositoryServing();
            val alpha  = driven.open(ALPHA);
            val beta   = driven.open(BETA);
            driven.answer(ALPHA, present("of alpha"));
            driven.answer(BETA, present("of beta"));
            driven.notifications(beta);
            driven.close(alpha);
            driven.change(Map.of(BETA, present("changed")));
            assertThat(driven.unsubscribed).containsExactly(unsubscriptionOf(ALPHA));
            assertThat(driven.notifications(beta)).containsExactly(Map.of(BETA, value("changed")));
        }

        @Test
        @DisplayName("closing the broker takes back the address under each PDP id")
        void whenTheBrokerIsClosedThenTheAddressIsTakenBackUnderEachPdpId() {
            val driven = Driven.withRepositoryServing();
            driven.open(ALPHA);
            driven.open(BETA);
            driven.carryOut(driven.state.close());
            assertThat(driven.unsubscribed).containsExactlyInAnyOrder(unsubscriptionOf(ALPHA), unsubscriptionOf(BETA));
        }
    }

    @Nested
    @DisplayName("when a source opens a subscriber of its own")
    class DependencyCycle {

        private static final ErrorValue DEPENDENCY_CYCLE = Value.error(BrokerState.ERROR_DEPENDENCY_CYCLE);

        @MethodSource
        @ParameterizedTest(name = "it asks for {0}")
        @DisplayName("a subscriber that depends on the attribute of the source that opened it is in a dependency cycle: an error at once and no further source")
        void whenASourceDependsOnItsOwnAttributeThenThatDependencyIsAnError(String asked,
                AttributeFinderInvocation dependency) {
            val driven = Driven.serving(A);
            driven.open(A);
            val source = driven.sourceOf(A);
            val nested = driven.openedBy(source.attributeSubscriptionId(), dependency);
            assertThat(driven.started).hasSize(1);
            assertThat(driven.notifications(nested)).containsExactly(Map.of(dependency, DEPENDENCY_CYCLE));
        }

        static Stream<Arguments> whenASourceDependsOnItsOwnAttributeThenThatDependencyIsAnError() {
            return Stream.of(arguments("the same invocation", A), arguments("a fresh attribute subscription", fresh(A)),
                    arguments("other options", invocation("served.a", GRACE_PERIOD)));
        }

        @Test
        @DisplayName("a subscriber a source opened that depends on an unrelated attribute is served as any other")
        void whenASourceDependsOnAnUnrelatedAttributeThenItIsBound() {
            val driven = Driven.serving(A, B);
            driven.open(A);
            val nested = driven.openedBy(driven.sourceOf(A).attributeSubscriptionId(), B);
            driven.deliver(B, value("b1"));
            assertThat(driven.notifications(nested)).containsExactly(Map.of(B, value("b1")));
        }

        @ValueSource(booleans = { false, true })
        @ParameterizedTest(name = "the second source asks for a fresh attribute subscription: {0}")
        @DisplayName("two sources that depend on each other are in a dependency cycle: the one that closes it has the error")
        void whenTwoSourcesDependOnEachOtherThenTheOneThatClosesTheDependencyCycleHasTheError(boolean isFresh) {
            val driven = Driven.serving(A, B);
            driven.open(A);
            val ofA        = driven.openedBy(driven.sourceOf(A).attributeSubscriptionId(), B);
            val dependency = isFresh ? fresh(A) : A;
            val ofB        = driven.openedBy(driven.sourceOf(B).attributeSubscriptionId(), dependency);
            assertThat(driven.started).hasSize(2);
            assertThat(driven.notifications(ofA)).isEmpty();
            assertThat(driven.notifications(ofB)).containsExactly(Map.of(dependency, DEPENDENCY_CYCLE));
        }

        @Test
        @DisplayName("a subscriber a replaced source opened is no part of a dependency cycle of the source that replaced it")
        void whenASourceIsReplacedThenTheSubscribersItOpenedCloseNoDependencyCycle() {
            val driven = Driven.serving(A, B);
            driven.open(A);
            driven.openedBy(driven.sourceOf(A).attributeSubscriptionId(), B);
            driven.load(A);
            val ofB = driven.openedBy(driven.sourceOf(B).attributeSubscriptionId(), A);
            driven.deliver(A, value("a1"));
            assertThat(driven.notifications(ofB)).containsExactly(Map.of(A, value("a1")));
        }

        @Test
        @DisplayName("a subscriber no source opened never has the error, also for an attribute that is in a dependency cycle")
        void whenNoSourceOpenedASubscriberThenItIsNotInADependencyCycle() {
            val driven = Driven.serving(A);
            driven.open(A);
            driven.openedBy(driven.sourceOf(A).attributeSubscriptionId(), A);
            val other = driven.open(A);
            driven.deliver(A, value("a1"));
            assertThat(driven.notifications(other)).containsExactly(Map.of(A, value("a1")));
        }

        @Test
        @DisplayName("the attribute subscription that holds the error is shared with nobody and gets no source when the catalog changes")
        void whenTheCatalogChangesThenTheErrorOfADependencyCycleStays() {
            val driven = Driven.serving(A);
            driven.open(A);
            val nested = driven.openedBy(driven.sourceOf(A).attributeSubscriptionId(), A);
            driven.notifications(nested);
            driven.load(A);
            assertThat(driven.started).hasSize(2);
            assertThat(driven.notifications(nested)).isEmpty();
        }
    }
}
