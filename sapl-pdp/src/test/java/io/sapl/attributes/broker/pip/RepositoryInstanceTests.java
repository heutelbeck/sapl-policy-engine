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
import static io.sapl.attributes.repository.PublishResult.Reason.CLOSED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryMultiplexer;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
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

    private static final String ONE = "one";
    private static final String TWO = "two";

    private static final Value IN_ONE = Value.of("stored in the instance one");
    private static final Value IN_TWO = Value.of("stored in the instance two");

    private static final AttributeFinderInvocation FROM_ONE = naming(ONE);
    private static final AttributeFinderInvocation FROM_TWO = naming(TWO);
    private static final AttributeAddress          ADDRESS  = AttributeAddress.fromInvocation(FROM_ONE);
    private static final String                    PDP_ID   = FROM_ONE.pdpId();

    @Test
    @DisplayName("the same address under one PDP id holds a value of its own in every instance, and an attribute gets the one of the instance its invocation names")
    void whenTwoInstancesHoldTheSameAddressThenEachAttributeGetsTheValueOfItsInstance() {
        val fromOne = new CopyOnWriteArrayList<Value>();
        val fromTwo = new CopyOnWriteArrayList<Value>();
        try (val instances = new TwoInstances()) {
            instances.of(ONE).put(PDP_ID, ADDRESS, IN_ONE);
            instances.of(TWO).put(PDP_ID, ADDRESS, IN_TWO);
            try (val broker = new PolicyInformationPointAttributeBroker(instances);
                    val one = broker.open("one", Set.of(FROM_ONE), recording(FROM_ONE, fromOne));
                    val two = broker.open("two", Set.of(FROM_TWO), recording(FROM_TWO, fromTwo))) {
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
        try (val instances = new TwoInstances();
                val broker = new PolicyInformationPointAttributeBroker(instances);
                val one = broker.open("one", Set.of(FROM_ONE), recording(FROM_ONE, fromOne));
                val two = broker.open("two", Set.of(FROM_TWO), recording(FROM_TWO, fromTwo))) {
            await().atMost(LIMIT)
                    .untilAsserted(() -> assertThat(List.<List<Value>>of(fromOne, fromTwo)).noneMatch(List::isEmpty));

            instances.of(ONE).put(PDP_ID, ADDRESS, IN_ONE);
            await().atMost(LIMIT).untilAsserted(() -> assertThat(fromOne).last().isEqualTo(IN_ONE));
            instances.of(TWO).put(PDP_ID, ADDRESS, IN_TWO);
            await().atMost(LIMIT).untilAsserted(() -> assertThat(fromTwo).last().isEqualTo(IN_TWO));

            assertThat(List.<List<Value>>of(fromOne, fromTwo)).satisfiesExactly(
                    values -> assertThat(values).doesNotContain(IN_TWO),
                    values -> assertThat(values).doesNotContain(IN_ONE));
        }
    }

    @Test
    @DisplayName("closing the broker takes back an address at the instance it subscribed it at")
    void whenTheBrokerClosesThenTheAddressIsTakenBackAtItsInstance() {
        val fromTwo = new CopyOnWriteArrayList<Value>();
        try (val instances = new TwoInstances()) {
            try (val broker = new PolicyInformationPointAttributeBroker(instances);
                    val two = broker.open("two", Set.of(FROM_TWO), recording(FROM_TWO, fromTwo))) {
                await().atMost(LIMIT).untilAsserted(() -> assertThat(fromTwo).isNotEmpty());
            }
            assertThat(List.of(instances.subscribed, instances.unsubscribed)).containsExactly(List.of(TWO),
                    List.of(TWO));
        }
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

    /**
     * An attribute repository with the two instances {@value #ONE} and
     * {@value #TWO} in memory. What names no instance finds every address
     * unavailable and is rejected.
     */
    private static final class TwoInstances implements AttributeRepository, AttributeRepositoryMultiplexer {

        final List<String> subscribed   = new CopyOnWriteArrayList<>();
        final List<String> unsubscribed = new CopyOnWriteArrayList<>();

        private final Map<String, AttributeRepository> instances = Map.of(ONE, new InMemoryAttributeRepository(), TWO,
                new InMemoryAttributeRepository());

        AttributeRepository of(String attributeRepository) {
            return instances.get(attributeRepository);
        }

        @Override
        public void registerListener(Listener listener) {
            instances.forEach((name, instance) -> instance
                    .registerListener((pdpId, changes) -> listener.onChange(name, pdpId, changes)));
        }

        @Override
        public void subscribe(String attributeRepository, String pdpId, Set<AttributeAddress> addresses,
                Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            subscribed.add(attributeRepository);
            of(attributeRepository).subscribe(pdpId, addresses, answer);
        }

        @Override
        public void unsubscribe(String attributeRepository, String pdpId, Set<AttributeAddress> addresses) {
            unsubscribed.add(attributeRepository);
            of(attributeRepository).unsubscribe(pdpId, addresses);
        }

        @Override
        public void publish(Transaction transaction, Consumer<PublishResult> callback) {
            callback.accept(new Rejected(CLOSED));
        }

        @Override
        public void publish(Transaction transaction) {
            // Names no instance.
        }

        @Override
        public void registerListener(RepositoryListener listener) {
            // Names no instance.
        }

        @Override
        public void subscribe(String pdpId, Set<AttributeAddress> addresses,
                Consumer<Map<AttributeAddress, AttributeValue>> answer) {
            val unavailable = new HashMap<AttributeAddress, AttributeValue>();
            addresses.forEach(address -> unavailable.put(address, new Unavailable(Value.error("No instance."))));
            answer.accept(unavailable);
        }

        @Override
        public void unsubscribe(String pdpId, Set<AttributeAddress> addresses) {
            // Names no instance.
        }

        @Override
        public void close() {
            instances.values().forEach(AttributeRepository::close);
        }
    }
}
