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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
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
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.AttributeAddress;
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
        val clock = new DeliveredValueClock();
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
                clock.arm();
                old.put(RED);
                try {
                    // The old source has read RED and waits for its timestamp to hand it to the broker.
                    clock.holding.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                    broker.swap(handle, new Palette(() -> replacement));
                } finally {
                    clock.released.complete(null);
                }
                assertThat(clock.holder.get().join(LIMIT)).isTrue();
                assertThat(received).containsExactly(BLUE);
                replacement.put(GRAY);
                await().atMost(LIMIT).untilAsserted(() -> assertThat(received).containsExactly(BLUE, GRAY));
            }
        }
    }

    @ValueSource(booleans = { true, false })
    @ParameterizedTest(name = "replacement supplied an explicit UNDEFINED: {0}")
    @DisplayName("a new PIP that tells there is no value replaces a known value with UNDEFINED, whether it delivers UNDEFINED or its stream ends without a value")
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
                val expected = List.of(BLUE, Value.UNDEFINED);
                await().atMost(LIMIT).untilAsserted(() -> assertThat(arrivals).isEqualTo(expected));
                val late = new CopyOnWriteArrayList<Value>();
                try (val later = broker.open("later", Set.of(invocation), values -> {
                    late.add(values.get(invocation).value());
                    return Set.of(invocation);
                })) {
                    await().atMost(LIMIT).untilAsserted(() -> assertThat(late).containsExactly(expected.getLast()));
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
        try (val repository = new InMemoryAttributeRepository()) {
            repository.put(color.pdpId(), AttributeAddress.fromInvocation(color), BLUE);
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
                    await().atMost(LIMIT)
                            .untilAsserted(() -> assertThat(notifications).containsExactly(fromRepository));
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
            }
        }
    }

    @Test
    @DisplayName("a PIP that is unloaded hands the attributes of several PDP ids back to the repository at once, each with its own value")
    void whenAPipServingSeveralPdpIdsIsUnloadedThenEachGetsItsRepositoryValue() {
        val ofHospital = invocationOf("hospital");
        val ofOther    = invocationOf("other");
        try (val repository = new InMemoryAttributeRepository()) {
            repository.put(ofHospital.pdpId(), AttributeAddress.fromInvocation(ofHospital), BLUE);
            repository.put(ofOther.pdpId(), AttributeAddress.fromInvocation(ofOther), RED);
            try (val broker = new PolicyInformationPointAttributeBroker(repository)) {
                val palette        = broker.load(publishing(Value.of("from the PIP")));
                val hospitalValues = new CopyOnWriteArrayList<Value>();
                val otherValues    = new CopyOnWriteArrayList<Value>();
                try (val hospital = broker.open("hospital", Set.of(ofHospital), recording(ofHospital, hospitalValues));
                        val other = broker.open("other", Set.of(ofOther), recording(ofOther, otherValues))) {
                    await().atMost(LIMIT).untilAsserted(() -> assertThat(List.of(hospitalValues, otherValues))
                            .allSatisfy(values -> assertThat(values).contains(Value.of("from the PIP"))));
                    palette.unload();
                    await().atMost(LIMIT).untilAsserted(() -> {
                        assertThat(hospitalValues).last().isEqualTo(BLUE);
                        assertThat(otherValues).last().isEqualTo(RED);
                    });
                }
            }
        }
    }

    @Test
    @DisplayName("a source that is replaced delivers nothing any more, also not a first value it read before")
    void whenThePreviousSourceDeliversAfterItWasReplacedThenThatValueIsDropped() throws Exception {
        val shortWait  = new AttributeOptions(Duration.ofMillis(200), Duration.ofHours(1), Duration.ofSeconds(1),
                Duration.ZERO, 5L, false);
        val base       = invocation();
        val invocation = new AttributeFinderInvocation(base.pdpId(), base.attributeName().full(), base.arguments(),
                shortWait, base.ctx());
        val previous   = new LatestSlotStream<Value>();
        val attempts   = new CopyOnWriteArrayList<LatestSlotStream<Value>>();
        val received   = new CopyOnWriteArrayList<Value>();
        val clock      = new DeliveredValueClock();
        clock.arm();
        try (val broker = new PolicyInformationPointAttributeBroker(null, clock)) {
            val handle = broker.load(new Palette(() -> previous));
            try (val subscriber = broker.open("subscriber", Set.of(invocation), inputs -> {
                received.add(inputs.get(invocation).value());
                return Set.of(invocation);
            })) {
                previous.put(BLUE);
                try {
                    // The previous source has read its first value and waits for its timestamp.
                    clock.holding.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
                    // Whoever replaces a PIP wants the new one to deliver. The replacement opens its
                    // source anew for every attempt to get a first value.
                    broker.swap(handle, new Palette(() -> {
                        val attempt = new LatestSlotStream<Value>();
                        attempts.add(attempt);
                        return attempt;
                    }));
                } finally {
                    clock.released.complete(null);
                }
                await().atMost(LIMIT).untilAsserted(() -> {
                    attempts.forEach(attempt -> attempt.put(RED));
                    assertThat(received).endsWith(RED);
                });
                assertThat(received).doesNotContain(BLUE);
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

    /** Records each value of one attribute dependency and keeps depending on it. */
    private static AttributeBindingsListener recording(AttributeFinderInvocation invocation, List<Value> values) {
        return bindings -> {
            val binding = bindings.get(invocation);
            if (binding != null) {
                values.add(binding.value());
            }
            return Set.of(invocation);
        };
    }

    static AttributeFinderInvocation invocationOf(String pdpId) {
        val context = new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
        return new AttributeFinderInvocation(pdpId, "palette.color", List.of(), new AttributeOptions(
                Duration.ofMinutes(1), Duration.ofHours(1), Duration.ofSeconds(1), Duration.ZERO, 0L, false), context);
    }

    static AttributeFinderInvocation invocation(String attribute, Duration gracePeriod) {
        val context = new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
        return new AttributeFinderInvocation("hospital", attribute, List.of(), new AttributeOptions(
                Duration.ofMinutes(1), Duration.ofHours(1), Duration.ofSeconds(1), gracePeriod, 0L, false), context);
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
