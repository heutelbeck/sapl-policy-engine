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
package io.sapl.extensions.attributerepository;

import static io.sapl.attributes.repository.PublishResult.APPLIED;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import lombok.val;

@Timeout(60)
@DisplayName("The broker of a node on its attribute repository instances")
class MultiplexingAttributeRepositoryBrokerTests {

    private static final Duration WAIT = Duration.ofSeconds(20);

    private static final String ALPHA   = "alpha";
    private static final String ONE     = "one";
    private static final String TWO     = "two";
    private static final String DENYING = "denying";

    private static final Value IN_ONE     = Value.of("stored in the instance one");
    private static final Value IN_TWO     = Value.of("stored in the instance two");
    private static final Value IN_DENYING = Value.of("stored in the instance that denies the PDP id");

    private static final AttributeFinderInvocation FROM_ONE     = naming(ONE);
    private static final AttributeFinderInvocation FROM_TWO     = naming(TWO);
    private static final AttributeFinderInvocation FROM_DENYING = naming(DENYING);
    private static final AttributeFinderInvocation FROM_MISSING = naming("missing");
    private static final AttributeAddress          ADDRESS      = AttributeAddress.fromInvocation(FROM_ONE);

    @Test
    @DisplayName("gives an attribute the value of the instance its invocation names, and an error if the name is no instance or the instance does not allow the PDP id")
    void whenInvocationsNameInstancesThenEachAttributeGetsTheValueOfItsInstanceOrAnError() {
        val fromOne     = new CopyOnWriteArrayList<Value>();
        val fromTwo     = new CopyOnWriteArrayList<Value>();
        val fromDenying = new CopyOnWriteArrayList<Value>();
        val fromMissing = new CopyOnWriteArrayList<Value>();
        val one         = new InMemoryAttributeRepository();
        val two         = new InMemoryAttributeRepository();
        val denying     = new InMemoryAttributeRepository();
        val instances   = new AttributeRepositoryInstances(
                List.of(new AttributeRepositoryInstance(ONE, one, PdpIds.ALL),
                        new AttributeRepositoryInstance(TWO, two, PdpIds.ALL),
                        new AttributeRepositoryInstance(DENYING, denying, new PdpIds(null, Set.of(ALPHA)))),
                ONE);
        try (val multiplexer = new MultiplexingAttributeRepository(instances);
                val broker = new PolicyInformationPointAttributeBroker(multiplexer)) {
            assertThat(List.of(publish(one, IN_ONE), publish(two, IN_TWO), publish(denying, IN_DENYING)))
                    .containsOnly(APPLIED);

            try (val first = broker.open("first", Set.of(FROM_ONE), recording(FROM_ONE, fromOne));
                    val second = broker.open("second", Set.of(FROM_TWO), recording(FROM_TWO, fromTwo));
                    val third = broker.open("third", Set.of(FROM_DENYING), recording(FROM_DENYING, fromDenying));
                    val fourth = broker.open("fourth", Set.of(FROM_MISSING), recording(FROM_MISSING, fromMissing))) {
                await().atMost(WAIT).untilAsserted(() -> {
                    assertThat(List.<List<Value>>of(fromOne, fromTwo)).containsExactly(List.of(IN_ONE),
                            List.of(IN_TWO));
                    assertThat(List.<List<Value>>of(fromDenying, fromMissing))
                            .allSatisfy(values -> assertThat(values).singleElement().isInstanceOf(ErrorValue.class));
                });
            }
        }
    }

    private static PublishResult publish(AttributeRepository repository, Value value) {
        val result = new CompletableFuture<PublishResult>();
        repository.put(ALPHA, ADDRESS, value, result::complete);
        return result.orTimeout(WAIT.toSeconds(), SECONDS).join();
    }

    private static AttributeFinderInvocation naming(String attributeRepository) {
        val context = new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
        val options = new AttributeOptions(Duration.ofMinutes(1), Duration.ofHours(1), Duration.ofSeconds(1),
                Duration.ZERO, 0L, false);
        val unnamed = new AttributeFinderInvocation(ALPHA, "test.a", List.of(), options, context);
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
}
