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
package io.sapl.pdp;

import io.sapl.api.attributes.AttributeFinderInvocation;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker;
import lombok.val;

import static io.sapl.api.test.pdp.PdpTestHelper.configuration;
import static io.sapl.api.test.pdp.PdpTestHelper.subscription;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Timeout(60)
@DisplayName("Head attribute finders in a streaming decision")
class HeadAttributeFinderTests {

    private static final Duration LIMIT = Duration.ofSeconds(5);
    private static final Duration QUIET = Duration.ofMillis(300);

    // Without a grace period an attribute subscription ends as soon as nothing depends on it,
    // so that the tests can observe the end.
    private static final String NO_GRACE = "[{gracePeriodMs: 0}]";
    private static final String HEAD_A   = "|<probe.a" + NO_GRACE + ">";
    private static final String LIVE_A   = "<probe.a" + NO_GRACE + ">";
    private static final String HEAD_B   = "|<probe.b" + NO_GRACE + ">";
    private static final String LIVE_B   = "<probe.b" + NO_GRACE + ">";

    private static List<Arguments> policiesThatEndUpReadingCapturedHeadValuesOnly() {
        return List
                .of(arguments("the head attribute finder is the only attribute", HEAD_A),
                        arguments("the captured head value short-circuits the only other attribute away",
                                HEAD_A + " || " + LIVE_B),
                        arguments("two head attribute finders", HEAD_A + " && " + HEAD_B));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("policiesThatEndUpReadingCapturedHeadValuesOnly")
    @DisplayName("when only captured head values are read then the attribute subscriptions end, nothing is evaluated again and the decision follows a new PDP configuration")
    void whenOnlyCapturedHeadValuesAreReadThenAttributeSubscriptionsEndAndTheStreamStaysOpen(String description,
            String condition) throws Exception {
        try (val pip = new ProbePip();
                val broker = new CountingBroker(pip);
                val components = pdp(broker, "policy \"captured head values\" permit %s;".formatted(condition))) {
            try (val decisions = components.pdp().decide(subscription("alice", "read", "file"))) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(pip.a.opened).hasValue(1));
                pip.a.emit(Value.TRUE);
                if (condition.contains(HEAD_B)) {
                    await().atMost(LIMIT).untilAsserted(() -> assertThat(pip.b.opened).hasValue(1));
                    pip.b.emit(Value.TRUE);
                }
                assertThat(decisions.awaitNext(LIMIT).decision()).isEqualTo(Decision.PERMIT);
                await().atMost(LIMIT).untilAsserted(() -> assertThat(List.of(pip.a.closed.get(), pip.b.closed.get()))
                        .containsExactly(1, pip.b.opened.get()));
                val iterations = broker.iterations.get();

                pip.a.emit(Value.FALSE);
                pip.b.emit(Value.FALSE);

                await().during(QUIET).atMost(LIMIT).untilAsserted(
                        () -> assertThat(List.of(broker.iterations.get(), pip.a.opened.get(), decisions.tryNext()))
                                .containsExactly(iterations, 1, Poll.empty()));

                components.pdpVoterSource()
                        .loadConfiguration(configuration("policy \"changed\" deny %s;".formatted(HEAD_A)));
                await().atMost(LIMIT).untilAsserted(() -> assertThat(pip.a.opened).hasValue(2));
                pip.a.emit(Value.TRUE);
                assertThat(decisions.awaitNext(LIMIT).decision()).isEqualTo(Decision.DENY);
            }
        }
    }

    @Test
    @DisplayName("when a multi-subscription reads captured head values only then the attribute subscription ends and nothing is evaluated again")
    void whenAMultiSubscriptionReadsCapturedHeadValuesOnlyThenTheAttributeSubscriptionEnds() throws Exception {
        try (val pip = new ProbePip();
                val broker = new CountingBroker(pip);
                val components = pdp(broker, "policy \"captured head values\" permit %s;".formatted(HEAD_A))) {
            val both = new MultiAuthorizationSubscription()
                    .addSubscription("alice", subscription("alice", "read", "file"))
                    .addSubscription("bob", subscription("bob", "read", "file"));
            try (val decisions = components.pdp().decideAll(both)) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(pip.a.opened).hasValue(1));
                pip.a.emit(Value.TRUE);
                val first = decisions.awaitNext(LIMIT);
                assertThat(List.of(first.getDecisionType("alice"), first.getDecisionType("bob")))
                        .containsExactly(Decision.PERMIT, Decision.PERMIT);
                await().atMost(LIMIT).untilAsserted(() -> assertThat(pip.a.closed).hasValue(1));
                val iterations = broker.iterations.get();

                pip.a.emit(Value.FALSE);

                await().during(QUIET).atMost(LIMIT).untilAsserted(
                        () -> assertThat(List.of(broker.iterations.get(), pip.a.opened.get(), decisions.tryNext()))
                                .containsExactly(iterations, 1, Poll.empty()));
            }
        }
    }

    @Test
    @DisplayName("when an attribute is read with and without head then both read the same first value, the head keeps it and the other follows")
    void whenAnAttributeIsReadWithAndWithoutHeadThenTheHeadKeepsTheFirstValueAndTheOtherFollows() throws Exception {
        val policy = """
                policy "first and current value"
                deny
                  true;
                advice [%s, %s]
                """.formatted(HEAD_A, LIVE_A);
        try (val pip = new ProbePip(); val broker = new CountingBroker(pip); val components = pdp(broker, policy)) {
            try (val decisions = components.pdp().decide(subscription("alice", "read", "file"))) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(pip.a.opened).hasValue(1));
                pip.a.emit(Value.of(1));
                val first = decisions.awaitNext(LIMIT).advice().getFirst();
                pip.a.emit(Value.of(2));
                val second = decisions.awaitNext(LIMIT).advice().getFirst();

                assertThat(List.of(first, second, pip.a.opened.get())).containsExactly(
                        Value.ofArray(Value.of(1), Value.of(1)), Value.ofArray(Value.of(1), Value.of(2)), 1);
            }
        }
    }

    @Test
    @DisplayName("when a second head attribute finder of the same attribute is reached later then it holds the first value of the first one without a new attribute subscription")
    void whenASecondHeadAttributeFinderIsReachedLaterThenItHoldsTheSameFirstValue() throws Exception {
        val policy = "policy \"same first value\" permit %s == 1 && %s == true && %s == 1;".formatted(HEAD_A, LIVE_B,
                HEAD_A);
        try (val pip = new ProbePip(); val broker = new CountingBroker(pip); val components = pdp(broker, policy)) {
            try (val decisions = components.pdp().decide(subscription("alice", "read", "file"))) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(pip.a.opened).hasValue(1));
                pip.a.emit(Value.of(1));
                await().atMost(LIMIT).untilAsserted(
                        () -> assertThat(List.of(pip.a.closed.get(), pip.b.opened.get())).containsExactly(1, 1));
                pip.b.emit(Value.TRUE);

                assertThat(List.of(decisions.awaitNext(LIMIT).decision(), pip.a.opened.get()))
                        .containsExactly(Decision.PERMIT, 1);
            }
        }
    }

    @Test
    @DisplayName("when the argument of a head attribute finder is an attribute then capturing the head value ends the attribute subscription of the argument as well")
    void whenTheArgumentOfAHeadAttributeFinderIsAnAttributeThenItsAttributeSubscriptionEndsToo() throws Exception {
        val policy = "policy \"nested\" permit |<probe.label(%s)%s> == \"red\";".formatted(LIVE_B, NO_GRACE);
        try (val pip = new ProbePip(); val broker = new CountingBroker(pip); val components = pdp(broker, policy)) {
            try (val decisions = components.pdp().decide(subscription("alice", "read", "file"))) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(pip.b.opened).hasValue(1));
                pip.b.emit(Value.of("color"));
                await().atMost(LIMIT).untilAsserted(() -> assertThat(pip.label.opened).hasValue(1));
                pip.label.emit(Value.of("red"));
                assertThat(decisions.awaitNext(LIMIT).decision()).isEqualTo(Decision.PERMIT);
                await().atMost(LIMIT).untilAsserted(
                        () -> assertThat(List.of(pip.b.closed.get(), pip.label.closed.get())).containsExactly(1, 1));
                val iterations = broker.iterations.get();

                pip.b.emit(Value.of("shape"));

                await().during(QUIET).atMost(LIMIT)
                        .untilAsserted(() -> assertThat(List.of(broker.iterations.get(), pip.b.opened.get(),
                                pip.label.opened.get(), decisions.tryNext()))
                                .containsExactly(iterations, 1, 1, Poll.empty()));
            }
        }
    }

    private static PDPComponents pdp(AttributeBroker broker, String... policies) {
        val components = PolicyDecisionPointBuilder.withoutDefaults().withAttributeBroker(broker).withNoRepositories()
                .build();
        components.pdpVoterSource().loadConfiguration(configuration(policies));
        return components;
    }

    /** The attribute broker of the PDP, counting how often it hands attribute bindings to an evaluation. */
    private static final class CountingBroker implements AttributeBroker {
        private final PolicyInformationPointAttributeBroker delegate   = new PolicyInformationPointAttributeBroker();
        private final AtomicInteger                         iterations = new AtomicInteger();

        CountingBroker(Object pip) {
            delegate.load(pip);
        }

        @Override
        public AttributeDependenciesSubscription open(String subscriptionId,
                Set<AttributeFinderInvocation> initialAttributeDependencies, AttributeBindingsListener listener) {
            return delegate.open(subscriptionId, initialAttributeDependencies, attributeBindings -> {
                iterations.incrementAndGet();
                return listener.onAttributeBindings(attributeBindings);
            });
        }

        @Override
        public void close() {
            delegate.close();
        }
    }

    @PolicyInformationPoint(name = "probe")
    public static final class ProbePip implements AutoCloseable {
        private final Source a     = new Source();
        private final Source b     = new Source();
        private final Source label = new Source();

        @EnvironmentAttribute
        public Stream<Value> a() {
            return a.open();
        }

        @EnvironmentAttribute
        public Stream<Value> b() {
            return b.open();
        }

        @EnvironmentAttribute
        public Stream<Value> label(Value of) {
            return label.open();
        }

        @Override
        public void close() {
            a.close();
            b.close();
            label.close();
        }
    }

    private static final class Source {
        private final AtomicInteger     opened = new AtomicInteger();
        private final AtomicInteger     closed = new AtomicInteger();
        private LatestSlotStream<Value> stream = new LatestSlotStream<>();

        synchronized Stream<Value> open() {
            if (opened.getAndIncrement() > 0) {
                stream = new LatestSlotStream<>();
            }
            stream.onClose(closed::incrementAndGet);
            return stream;
        }

        synchronized void emit(Value value) {
            stream.put(value);
        }

        synchronized void close() {
            stream.close();
        }
    }
}
