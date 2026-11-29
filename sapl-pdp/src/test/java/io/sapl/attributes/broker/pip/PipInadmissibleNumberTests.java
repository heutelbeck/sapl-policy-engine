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

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.Streams;
import io.sapl.pdp.PolicyDecisionPointBuilder;
import lombok.val;

@Timeout(value = 30, unit = TimeUnit.SECONDS)
@DisplayName("Attribute finders that construct a number outside the value model")
class PipInadmissibleNumberTests {

    private static final BigDecimal INADMISSIBLE = new BigDecimal("1E-1001");

    private static final String ON_ERROR_POLICY = """
            policy "error seen"
            permit
                action == "on-error";
                reflect.isError(<probe.%s[{retries: 0}]>);
            """;

    private static final String HEALTHY_POLICY = """
            policy "healthy"
            permit
                action == "healthy";
                <probe.healthy> == 1;
            """;

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "thrownByMethod", "thrownByStream", "thrownAfterFirstValue", "thrownWhileMapping",
            "thrownByDeferredFactory", "thrownWhilePolling", "thrownByBlockingSource" })
    @DisplayName("the policy sees an error value, and the decision point goes on answering")
    void whenAttributeFinderThrowsThenErrorValueAndOtherAttributesAreServed(String attribute) throws Exception {
        val subscription = AuthorizationSubscription.of("alice", "on-error", "report");
        val healthy      = AuthorizationSubscription.of("alice", "healthy", "report");
        try (val components = PolicyDecisionPointBuilder.withDefaults().withPolicyInformationPoint(new ProbePip())
                .withPolicies(ON_ERROR_POLICY.formatted(attribute), HEALTHY_POLICY).build();
                val decisions = components.pdp().decide(subscription)) {
            var decision = decisions.awaitNext().decision();
            while (decision != Decision.PERMIT) {
                decision = decisions.awaitNext().decision();
            }
            assertThat(List.of(decision, components.pdp().decideOnce(healthy).decision()))
                    .containsOnly(Decision.PERMIT);
        }
    }

    @PolicyInformationPoint(name = "probe")
    public static class ProbePip {

        private static Value inadmissible() {
            return new NumberValue(INADMISSIBLE);
        }

        @EnvironmentAttribute
        public Stream<Value> healthy() {
            return Streams.just(Value.ONE);
        }

        @EnvironmentAttribute
        public Stream<Value> thrownByMethod() {
            return Streams.just(inadmissible());
        }

        @EnvironmentAttribute
        public Stream<Value> thrownByStream() {
            return new ThrowingStream(false);
        }

        @EnvironmentAttribute
        public Stream<Value> thrownAfterFirstValue() {
            return new ThrowingStream(true);
        }

        @EnvironmentAttribute
        public Stream<Value> thrownWhileMapping() {
            return Streams.map(Streams.just(Value.ONE), ignored -> inadmissible());
        }

        @EnvironmentAttribute
        public Stream<Value> thrownByDeferredFactory() {
            return Streams.defer(() -> Streams.just(inadmissible()));
        }

        @EnvironmentAttribute
        public Stream<Value> thrownWhilePolling() {
            return Streams.poll(Duration.ofMillis(50), ProbePip::inadmissible);
        }

        @EnvironmentAttribute
        public Stream<Value> thrownByBlockingSource() {
            return Streams.fromBlockingSource(ProbePip::inadmissible);
        }
    }

    /** A stream that constructs the number when it is asked for a value, at once or after a first value. */
    private static final class ThrowingStream implements Stream<Value> {

        private boolean valueLeft;

        ThrowingStream(boolean valueLeft) {
            this.valueLeft = valueLeft;
        }

        @Override
        public Value awaitNext() {
            if (valueLeft) {
                valueLeft = false;
                return Value.ONE;
            }
            return ProbePip.inadmissible();
        }

        @Override
        public Poll<Value> tryNext() {
            return Poll.value(awaitNext());
        }

        @Override
        public void close() {
            // Holds nothing to release.
        }
    }
}
