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

import static io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.LIMIT;
import static io.sapl.attributes.broker.pip.AttributeSourceReplacementTests.invocation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.None;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.RepositoryListener;
import io.sapl.attributes.repository.Transaction;
import lombok.val;

/**
 * How the broker reads an attribute from the attribute repository instance
 * its invocation names.
 */
@Timeout(20)
@DisplayName("Reading from the attribute repository instance an invocation names")
class RepositoryInstanceTests {

    private static final String ONE   = "one";
    private static final String TWO   = "two";
    private static final String THREE = "three";

    private static final Value IN_ONE = Value.of("stored in the instance one");
    private static final Value IN_TWO = Value.of("stored in the instance two");

    private static final AttributeFinderInvocation NAMING_NONE = invocation();
    private static final AttributeFinderInvocation FROM_ONE    = naming(ONE);
    private static final AttributeFinderInvocation FROM_TWO    = naming(TWO);
    private static final AttributeAddress          ADDRESS     = AttributeAddress.fromInvocation(FROM_ONE);
    private static final String                    PDP_ID      = FROM_ONE.pdpId();

    private final Recording one = new Recording();
    private final Recording two = new Recording();

    @Test
    @DisplayName("the same address under one PDP id holds a value of its own in every instance, and an attribute gets the one of the instance its invocation names")
    void whenTwoInstancesHoldTheSameAddressThenEachAttributeGetsTheValueOfItsInstance() {
        val fromOne = new CopyOnWriteArrayList<Value>();
        val fromTwo = new CopyOnWriteArrayList<Value>();
        try (val registry = twoInstances()) {
            one.put(PDP_ID, ADDRESS, IN_ONE);
            two.put(PDP_ID, ADDRESS, IN_TWO);
            try (val broker = new PolicyInformationPointAttributeBroker(registry);
                    val first = broker.open("one", Set.of(FROM_ONE), recording(FROM_ONE, fromOne));
                    val second = broker.open("two", Set.of(FROM_TWO), recording(FROM_TWO, fromTwo))) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(List.<List<Value>>of(fromOne, fromTwo))
                        .containsExactly(List.of(IN_ONE), List.of(IN_TWO)));
            }
        }
    }

    @Test
    @DisplayName("a change in one instance reaches the attributes read from that instance and no attribute read from another")
    void whenAnInstanceChangesThenOnlyTheAttributesReadFromItChange() {
        val fromOne = new CopyOnWriteArrayList<Value>();
        val fromTwo = new CopyOnWriteArrayList<Value>();
        try (val registry = twoInstances();
                val broker = new PolicyInformationPointAttributeBroker(registry);
                val first = broker.open("one", Set.of(FROM_ONE), recording(FROM_ONE, fromOne));
                val second = broker.open("two", Set.of(FROM_TWO), recording(FROM_TWO, fromTwo))) {
            await().atMost(LIMIT)
                    .untilAsserted(() -> assertThat(List.<List<Value>>of(fromOne, fromTwo)).noneMatch(List::isEmpty));

            one.put(PDP_ID, ADDRESS, IN_ONE);
            await().atMost(LIMIT).untilAsserted(() -> assertThat(fromOne).last().isEqualTo(IN_ONE));
            two.put(PDP_ID, ADDRESS, IN_TWO);
            await().atMost(LIMIT).untilAsserted(() -> assertThat(fromTwo).last().isEqualTo(IN_TWO));

            assertThat(List.<List<Value>>of(fromOne, fromTwo)).satisfiesExactly(
                    values -> assertThat(values).doesNotContain(IN_TWO),
                    values -> assertThat(values).doesNotContain(IN_ONE));
        }
    }

    @Test
    @DisplayName("an attribute whose invocation names no instance reads the default instance and follows its changes")
    void whenInvocationNamesNoInstanceThenTheAttributeFollowsTheDefaultInstance() {
        val values = new CopyOnWriteArrayList<Value>();
        try (val registry = twoInstances();
                val broker = new PolicyInformationPointAttributeBroker(registry);
                val subscription = broker.open("none", Set.of(NAMING_NONE), recording(NAMING_NONE, values))) {
            await().atMost(LIMIT).untilAsserted(() -> assertThat(values).isNotEmpty());

            one.put(PDP_ID, ADDRESS, IN_ONE);

            await().atMost(LIMIT).untilAsserted(() -> assertThat(values).last().isEqualTo(IN_ONE));
        }
    }

    @ValueSource(strings = { THREE, TWO })
    @ParameterizedTest(name = "the instance {0}")
    @DisplayName("an attribute whose PDP id gets no instance under the name is an error that tells why: no instance has the name, or the instance does not allow the PDP id")
    void whenPdpIdGetsNoInstanceThenTheAttributeIsAnErrorThatTellsWhy(String name) {
        val values = new CopyOnWriteArrayList<Value>();
        val named  = naming(name);
        try (val registry = AttributeRepositoryRegistry.builder().register(ONE, one)
                .registerDenying(TWO, two, Set.of(PDP_ID)).build();
                val broker = new PolicyInformationPointAttributeBroker(registry);
                val subscription = broker.open("refused", Set.of(named), recording(named, values))) {
            val refusal = registry.repositoryFor(PDP_ID, name);

            await().atMost(LIMIT).untilAsserted(() -> assertThat(refusal).isInstanceOfSatisfying(None.class,
                    none -> assertThat(values).containsExactly(Value.error(none.reason()))));
        }
    }

    @Test
    @DisplayName("closing the broker takes back an address at the instance it subscribed it at")
    void whenTheBrokerClosesThenTheAddressIsTakenBackAtItsInstance() {
        val fromTwo = new CopyOnWriteArrayList<Value>();
        try (val registry = twoInstances()) {
            try (val broker = new PolicyInformationPointAttributeBroker(registry);
                    val second = broker.open("two", Set.of(FROM_TWO), recording(FROM_TWO, fromTwo))) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(fromTwo).isNotEmpty());
            }

            assertThat(List.of(one.subscribed, one.unsubscribed, two.subscribed, two.unsubscribed))
                    .extracting(AtomicInteger::get).containsExactly(0, 0, 1, 1);
        }
    }

    /** The instances one and two, with one as the default instance. */
    private AttributeRepositoryRegistry twoInstances() {
        return AttributeRepositoryRegistry.builder().register(ONE, one).register(TWO, two).defaultRepository(ONE)
                .build();
    }

    private static AttributeFinderInvocation naming(String attributeRepository) {
        val unnamed = invocation();
        return new AttributeFinderInvocation(unnamed.pdpId(), unnamed.attributeName(), unnamed.entity(),
                unnamed.arguments(), unnamed.options(), unnamed.ctx(), attributeRepository);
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

    /** A repository in memory that counts how often it is subscribed and unsubscribed. */
    private static final class Recording implements AttributeRepository {

        final AtomicInteger subscribed   = new AtomicInteger();
        final AtomicInteger unsubscribed = new AtomicInteger();

        private final AttributeRepository repository = new InMemoryAttributeRepository();

        @Override
        public void publish(Transaction transaction, Consumer<PublishResult> callback) {
            repository.publish(transaction, callback);
        }

        @Override
        public void publish(Transaction transaction) {
            repository.publish(transaction);
        }

        @Override
        public void registerListener(RepositoryListener listener) {
            repository.registerListener(listener);
        }

        @Override
        public void subscribe(String pdpId, Set<AttributeAddress> addresses,
                Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            subscribed.incrementAndGet();
            repository.subscribe(pdpId, addresses, answer);
        }

        @Override
        public void unsubscribe(String pdpId, Set<AttributeAddress> addresses) {
            unsubscribed.incrementAndGet();
            repository.unsubscribe(pdpId, addresses);
        }

        @Override
        public void close() {
            repository.close();
        }
    }
}
