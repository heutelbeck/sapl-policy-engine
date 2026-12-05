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

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.Value;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import lombok.val;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A swap while an attribute subscription without subscribers waits out its
 * grace period. Nobody depends on it, so the swap releases its source and opens
 * no replacement for it.
 */
@DisplayName("A swap during the grace period")
class SwapDuringGracePeriodTests {

    // Long enough that the swap falls into it.
    private static final Duration GRACE_PERIOD = Duration.ofSeconds(1);

    @PolicyInformationPoint(name = "reclaim")
    public static class CountingPip {
        static final AtomicInteger OPENS  = new AtomicInteger();
        static final AtomicInteger CLOSES = new AtomicInteger();

        @EnvironmentAttribute
        public Stream<Value> latest() {
            OPENS.incrementAndGet();
            val stream = new LatestSlotStream<Value>();
            stream.onClose(CLOSES::incrementAndGet);
            stream.put(Value.of("value"));
            return stream;
        }
    }

    private static AttributeFinderInvocation envInvocation(String fqn) {
        val invocation = new AttributeFinderInvocation("test-pdp", fqn, List.of(),
                new AttributeOptions(Duration.ofSeconds(1), Duration.ofMillis(100), Duration.ofMillis(100),
                        GRACE_PERIOD, 0L, false),
                new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT));
        return invocation;
    }

    @Test
    @DisplayName("releases the source of an attribute subscription in its grace period at once and opens no replacement")
    void whenSwapDuringGracePeriodThenItsSourceIsReleasedAtOnce() {
        CountingPip.OPENS.set(0);
        CountingPip.CLOSES.set(0);
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            val handle     = broker.load(new CountingPip());
            val invocation = envInvocation("reclaim.latest");

            val subscription = broker.open("s1", Set.of(invocation), bindings -> Set.of(invocation));
            Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> CountingPip.OPENS.get() == 1);

            subscription.close();
            assertThat(broker.attributeSubscriptionCount()).isOne();
            broker.swap(handle, new CountingPip());

            assertThat(broker.attributeSubscriptionCount()).isZero();
            Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> CountingPip.CLOSES.get() == 1);
            // Not even the end of the grace period brings up a replacement.
            Awaitility.await().during(GRACE_PERIOD.multipliedBy(3).dividedBy(2)).atMost(Duration.ofSeconds(5))
                    .until(() -> CountingPip.OPENS.get() == 1 && broker.attributeSubscriptionCount() == 0);
        }
    }
}
