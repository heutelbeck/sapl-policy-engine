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
package io.sapl.reactive.pdp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.reactivestreams.Publisher;

import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.pdp.PDPComponents;
import io.sapl.pdp.PolicyDecisionPointBuilder;
import io.sapl.pdp.interceptors.ReportingDecisionInterceptor;
import lombok.val;
import reactor.core.publisher.Flux;

/**
 * A function library inside the JVM returns an obligation nested so deeply
 * that the reporting decision interceptor overflows the stack while it logs
 * the decision. The reactive API, which the Spring PEPs use, must answer the
 * subscriber with INDETERMINATE.
 */
@DisplayName("A deeply nested obligation through the reactive PDP with a reporting interceptor")
class DeeplyNestedValueOverReactivePdpTests {

    private static final int      BEYOND_EVERY_WALK = 20_000;
    private static final Duration TIMEOUT           = Duration.ofSeconds(5);

    private static final String POLICY = """
            policy "deep" permit action == "deep"; obligation deep.object(resource)
            """;

    private Thread.@Nullable UncaughtExceptionHandler previousHandler;

    @BeforeEach
    void keepUncaughtErrorsOutOfTheOutput() {
        previousHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {});
    }

    @AfterEach
    void restoreUncaughtHandler() {
        Thread.setDefaultUncaughtExceptionHandler(previousHandler);
    }

    @FunctionLibrary(name = "deep")
    public static class DeepLibrary {
        @Function
        public static Value object(NumberValue depth) {
            Value value = Value.of(1);
            for (int level = 0; level < depth.value().intValue(); level++) {
                value = ObjectValue.builder().put("k", value).build();
            }
            return value;
        }
    }

    private static PDPComponents pdpWithTextReport() {
        return PolicyDecisionPointBuilder.withDefaults().withFunctionLibrary(new DeepLibrary())
                .withDecisionInterceptor(new ReportingDecisionInterceptor(false, false, false, true, false, false))
                .withPolicies(POLICY).build();
    }

    /** The first signal of a publisher, a value or an error, or nothing if none came in time. */
    private static CompletableFuture<Object> firstSignalOf(Publisher<AuthorizationDecision> decisions) {
        val signal = new CompletableFuture<Object>();
        Flux.from(decisions).take(1).subscribe(signal::complete, signal::complete);
        return signal;
    }

    static Stream<Arguments> requests() {
        return Stream.of(arguments("a one-shot request", (Request) (pdp, subscription) -> pdp.decideOnce(subscription)),
                arguments("a streaming subscription", (Request) (pdp, subscription) -> pdp.decide(subscription)));
    }

    @MethodSource("requests")
    @ParameterizedTest(name = "{0} gets INDETERMINATE")
    @DisplayName("a request whose report overflows the stack gets INDETERMINATE")
    void whenTheReportOverflowsTheStackThenTheRequestIsIndeterminate(String kind, Request request) throws Exception {
        try (val components = pdpWithTextReport()) {
            val pdp = new DelegatingReactivePolicyDecisionPoint(components.pdp());

            val signal = firstSignalOf(
                    request.send(pdp, AuthorizationSubscription.of("alice", "deep", BEYOND_EVERY_WALK)));

            assertThat(signal).succeedsWithin(TIMEOUT).isEqualTo(AuthorizationDecision.INDETERMINATE);
        }
    }

    @FunctionalInterface
    interface Request {
        Publisher<AuthorizationDecision> send(DelegatingReactivePolicyDecisionPoint pdp,
                AuthorizationSubscription subscription);
    }
}
