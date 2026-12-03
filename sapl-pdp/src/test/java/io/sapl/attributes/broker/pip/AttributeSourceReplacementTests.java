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

import static java.lang.invoke.MethodHandles.lookup;
import static java.lang.invoke.MethodHandles.privateLookupIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.repository.InMemoryAttributeRepository;
import io.sapl.attributes.broker.repository.RepositoryKey;
import io.sapl.pdp.PolicyDecisionPointBuilder;
import lombok.val;

@Timeout(15)
@DisplayName("Observations across PIP source replacement")
class AttributeSourceReplacementTests {

    static final Duration      LIMIT = Duration.ofSeconds(5);
    private static final Value BLUE  = Value.of("blue");
    private static final Value RED   = Value.of("red");
    private static final Value GRAY  = Value.of("gray");

    @Test
    @DisplayName("a closed source cannot deliver a value it already read before it was replaced")
    void whenAReadCompletesBeforeReplacementThenItCannotChangeTheCurrentAttributeBinding() throws Exception {
        val           firstPublisher  = new AtomicReference<Thread>();
        val           nextObservation = new CompletableFuture<Void>();
        val           allowTimestamp  = new CompletableFuture<Void>();
        InstantSource clock           = () -> {
                                          if (!firstPublisher.compareAndSet(null, Thread.currentThread())
                                                  && firstPublisher.get() == Thread.currentThread()) {
                                              nextObservation.complete(null);
                                              allowTimestamp.orTimeout(LIMIT.toMillis(), TimeUnit.MILLISECONDS).join();
                                          }
                                          return Instant.EPOCH;
                                      };
        try (val broker = new PolicyInformationPointAttributeBroker(null, clock)) {
            val old         = new LatestSlotStream<Value>();
            val replacement = new LatestSlotStream<Value>();
            val handle      = broker.load(new Palette(() -> old));
            val invocation  = invocation();
            val received    = new CopyOnWriteArrayList<Value>();
            try (val subscription = broker.open("subscriber", Set.of(invocation), values -> {
                received.add(values.get(invocation).value());
                return Set.of(invocation);
            })) {
                old.put(BLUE);
                await().atMost(LIMIT).until(() -> received.contains(BLUE));
                val publisher = firstPublisher.get();
                old.put(RED);
                try {
                    nextObservation.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                    // The old delivery thread has a real value, but it cannot be accepted until the timestamp is
                    // available.
                    broker.swap(handle, new Palette(() -> replacement));
                } finally {
                    allowTimestamp.complete(null);
                }
                assertThat(publisher.join(LIMIT)).isTrue();
                assertThat(received).containsExactly(BLUE);
                replacement.put(GRAY);
                await().atMost(LIMIT).untilAsserted(() -> assertThat(received).containsExactly(BLUE, GRAY));
            }
        }
    }

    @ValueSource(booleans = { true, false })
    @ParameterizedTest(name = "replacement supplied an explicit UNDEFINED: {0}")
    @DisplayName("UNDEFINED replaces a known value only when the new PIP itself delivers it")
    void whenReplacementCompletesThenItsObservedValuesDetermineTheCurrentObservation(boolean pipDeliversUndefined)
            throws Exception {
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            val original   = broker.load(publishing(BLUE));
            val invocation = invocation();
            val arrivals   = new CopyOnWriteArrayList<Value>();
            try (val current = broker.open("current", Set.of(invocation), values -> {
                arrivals.add(values.get(invocation).value());
                return Set.of(invocation);
            })) {
                await().atMost(LIMIT).until(() -> arrivals.contains(BLUE));
                val drained     = new CompletableFuture<Void>();
                val replacement = new LatestSlotStream<Value>();
                replacement.onClose(() -> drained.complete(null));
                if (pipDeliversUndefined) {
                    replacement.put(Value.UNDEFINED);
                }
                replacement.complete();
                val next = broker.swap(original, new Palette(() -> replacement));
                drained.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                val expected = pipDeliversUndefined ? List.of(BLUE, Value.UNDEFINED) : List.of(BLUE);
                if (pipDeliversUndefined) {
                    await().atMost(LIMIT).untilAsserted(() -> assertThat(arrivals).isEqualTo(expected));
                } else {
                    await().during(Duration.ofMillis(250)).atMost(LIMIT)
                            .untilAsserted(() -> assertThat(arrivals).isEqualTo(expected));
                }
                val late = new CopyOnWriteArrayList<Value>();
                try (val later = broker.open("later", Set.of(invocation), values -> {
                    late.add(values.get(invocation).value());
                    return Set.of(invocation);
                })) {
                    assertThat(late).containsExactly(expected.getLast());
                    broker.swap(next, publishing(GRAY));
                    await().atMost(LIMIT)
                            .untilAsserted(() -> assertThat(late).containsExactly(expected.getLast(), GRAY));
                }
            }
        }
    }

    @Test
    @DisplayName("a public decision and a new one-shot decision both apply an explicit replacement UNDEFINED")
    void whenTheNewPipDeliversUndefinedThenOngoingAndNewPublicDecisionsUseIt() throws Exception {
        val policy  = """
                policy "Display blue labels"
                permit
                  <palette.color> == "blue";
                """;
        val request = AuthorizationSubscription.of("reader", "display", "label");
        try (val components = PolicyDecisionPointBuilder.withoutDefaults().withPolicy(policy).build()) {
            val broker = (PolicyInformationPointAttributeBroker) components.attributeBroker();
            val handle = broker.load(publishing(BLUE));
            try (val ongoing = components.pdp().decide(request)) {
                assertThat(ongoing.awaitNext(LIMIT).decision()).isEqualTo(Decision.PERMIT);
                broker.swap(handle, publishing(Value.UNDEFINED));
                val independent = new AuthorizationSubscription(request.subject(), request.action(), request.resource(),
                        request.environment(), Value.ofObject(Map.of("reader", Value.of("independent"))));
                assertThat(components.pdp().decideOnce(independent).decision()).isEqualTo(Decision.DENY);
                await().atMost(LIMIT).untilAsserted(
                        () -> assertThat(components.pdp().decideOnce(request).decision()).isEqualTo(Decision.DENY));
                assertThat(ongoing.awaitNext(LIMIT).decision()).isEqualTo(Decision.DENY);
            }
        }
    }

    @Test
    @DisplayName("a PIP that takes over an attribute from the repository keeps the repository value until its own first value")
    void whenAPipTakesOverFromTheRepositoryThenTheRepositoryValueStaysUntilThePipDelivers() {
        val color         = invocation();
        val tick          = invocation("clock.tick");
        val both          = new LinkedHashSet<>(List.of(color, tick));
        val colors        = new LatestSlotStream<Value>();
        val ticks         = new LatestSlotStream<Value>();
        val first         = Value.of(1);
        val second        = Value.of(2);
        val notifications = new CopyOnWriteArrayList<List<Optional<Value>>>();
        val repository    = new InMemoryAttributeRepository();
        repository.publish(RepositoryKey.fromInvocation(color), BLUE);
        try (val broker = new PolicyInformationPointAttributeBroker(repository)) {
            broker.load(new Ticker(() -> ticks));
            ticks.put(first);
            try (val subscriber = broker.open("subscriber", both, inputs -> {
                notifications.add(List.of(Optional.ofNullable(inputs.get(color)).map(AttributeBinding::value),
                        Optional.ofNullable(inputs.get(tick)).map(AttributeBinding::value)));
                return both;
            })) {
                val fromRepository  = notification(BLUE, first);
                val whileTakingOver = notification(BLUE, second);
                val fromPip         = notification(RED, second);
                await().atMost(LIMIT).untilAsserted(() -> assertThat(notifications).containsExactly(fromRepository));
                val palette = broker.load(new Palette(() -> colors));
                // The takeover itself is no notification: the subscriber goes on with the repository value.
                await().during(Duration.ofMillis(250)).atMost(LIMIT)
                        .untilAsserted(() -> assertThat(notifications).containsExactly(fromRepository));
                ticks.put(second);
                await().atMost(LIMIT).untilAsserted(
                        () -> assertThat(notifications).containsExactly(fromRepository, whileTakingOver));
                colors.put(RED);
                await().atMost(LIMIT).untilAsserted(
                        () -> assertThat(notifications).containsExactly(fromRepository, whileTakingOver, fromPip));
                palette.unload();
                await().atMost(LIMIT).untilAsserted(() -> assertThat(notifications).containsExactly(fromRepository,
                        whileTakingOver, fromPip, whileTakingOver));
            }
        } finally {
            repository.close();
        }
    }

    @Test
    @DisplayName("a first value the previous source delivers while its replacement opens is kept until the replacement delivers")
    void whenThePreviousSourceDeliversWhileItsReplacementOpensThenThatValueIsKept() throws Exception {
        val shortWait  = new AttributeOptions(Duration.ofMillis(200), Duration.ofHours(1), Duration.ofSeconds(1),
                Duration.ZERO, 5L, false);
        val base       = invocation();
        val invocation = new AttributeFinderInvocation(base.pdpId(), base.attributeName().full(), base.arguments(),
                shortWait, base.ctx());
        val previous   = new LatestSlotStream<Value>();
        val attempts   = new CopyOnWriteArrayList<LatestSlotStream<Value>>();
        val received   = new CopyOnWriteArrayList<Value>();
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            val handle = broker.load(new Palette(() -> previous));
            try (val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                received.add(inputs.get(invocation).value());
                return Set.of(invocation);
            })) {
                // The previous source has no value when the replacement is selected. It
                // delivers its first one while the replacement is being opened. The
                // replacement opens its source anew for every attempt to get a first value.
                broker.swap(handle, new Palette(() -> {
                    previous.put(BLUE);
                    await().atMost(LIMIT).until(() -> received.contains(BLUE));
                    val attempt = new LatestSlotStream<Value>();
                    attempts.add(attempt);
                    return attempt;
                }));
                // The wait of the replacement for its first value runs out. The value it took
                // over stays, and the first value placeholder does not replace it.
                await().during(shortWait.initialTimeOut().multipliedBy(3)).atMost(LIMIT)
                        .untilAsserted(() -> assertThat(received).containsExactly(BLUE));
                await().atMost(LIMIT).untilAsserted(() -> {
                    attempts.forEach(attempt -> attempt.put(RED));
                    assertThat(received).startsWith(BLUE).endsWith(RED).containsOnly(BLUE, RED);
                });
            }
        }
    }

    private static List<Optional<Value>> notification(Value color, Value tick) {
        return List.of(Optional.of(color), Optional.of(tick));
    }

    static AttributeFinderInvocation invocation() {
        return invocation("palette.color");
    }

    static AttributeFinderInvocation invocation(String attribute) {
        return invocation(attribute, Duration.ZERO);
    }

    static AttributeFinderInvocation invocation(String attribute, Duration gracePeriod) {
        val context = new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
        return new AttributeFinderInvocation("tenant", attribute, List.of(), new AttributeOptions(Duration.ofMinutes(1),
                Duration.ofHours(1), Duration.ofSeconds(1), gracePeriod, 0L, false), context);
    }

    static Object monitorOf(AttributeSubscription attributeSubscription) throws ReflectiveOperationException {
        val type = AttributeSubscription.class;
        return privateLookupIn(type, lookup()).findVarHandle(type, "lock", Object.class).get(attributeSubscription);
    }

    private static Palette publishing(Value value) {
        return new Palette(() -> {
            val stream = new LatestSlotStream<Value>();
            stream.put(value);
            return stream;
        });
    }

    @PolicyInformationPoint(name = "clock")
    static final class Ticker {
        private final Supplier<Stream<Value>> source;

        Ticker(Supplier<Stream<Value>> source) {
            this.source = source;
        }

        @EnvironmentAttribute
        public Stream<Value> tick() {
            return source.get();
        }
    }

    @PolicyInformationPoint(name = "palette")
    static final class Palette {
        private final Supplier<Stream<Value>> source;

        Palette(Supplier<Stream<Value>> source) {
            this.source = source;
        }

        @EnvironmentAttribute
        public Stream<Value> color() {
            return source.get();
        }
    }
}
