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

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.github.valfirst.slf4jtest.LoggingEvent;
import com.github.valfirst.slf4jtest.TestLoggerFactory;

import io.sapl.api.attributes.Attribute;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.DecisionInterceptor;
import io.sapl.api.stream.QueueStream;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.Streams;
import io.sapl.pdp.interceptors.ReportingDecisionInterceptor;
import lombok.val;
import org.slf4j.event.Level;

/**
 * A policy information point or a function library inside the JVM can hand
 * the engine a value nested so deeply that walking it recursively overflows
 * the stack. Wherever that happens, the engine must answer the affected
 * subscription with a decision, keep serving every other subscription and
 * recover as soon as a sound value arrives.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS)
@DisplayName("Deeply nested values from a PIP or a function")
class DeeplyNestedValueContainmentTests {

    /**
     * Deep enough that toString, equals and hashCode overflow the stack. The
     * depth from which a walk overflows moves with what the just-in-time
     * compiler has compiled so far and was measured between 10,000 and 20,000
     * levels, so this depth is far beyond it.
     */
    private static final int BEYOND_EVERY_WALK = 100_000;

    private static final Duration ANSWER_TIMEOUT = Duration.ofSeconds(5);

    private static final String DEEP_MEMBER = "k";

    private static final List<Throwable> UNCAUGHT = new CopyOnWriteArrayList<>();

    private Thread.@Nullable UncaughtExceptionHandler previousHandler;

    @BeforeEach
    void recordUncaughtErrors() {
        UNCAUGHT.clear();
        TestLoggerFactory.clearAll();
        previousHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> UNCAUGHT.add(error));
    }

    @AfterEach
    void restoreUncaughtHandler() {
        Thread.setDefaultUncaughtExceptionHandler(previousHandler);
    }

    static Value deepObject(int depth) {
        Value value = Value.of(1);
        for (int level = 0; level < depth; level++) {
            value = ObjectValue.builder().put(DEEP_MEMBER, value).build();
        }
        return value;
    }

    /**
     * Computes the hash of a value on a thread with a large stack. The value
     * caches its hash, as a source does that keeps its values in a set. So only
     * comparing two such values overflows the stack, whatever the stack of the
     * evaluation that hashes them again.
     */
    static Value hashedOnALargeStack(Value value) {
        val thread = new Thread(null, value::hashCode, "large-stack", 1L << 30);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return value;
    }

    @FunctionLibrary(name = "deep")
    public static class DeepLibrary {
        @Function
        public static Value object(NumberValue depth) {
            return deepObject(depth.value().intValue());
        }

        @Function
        public static Value isObject(Value value) {
            return Value.of(value instanceof ObjectValue);
        }
    }

    /**
     * An environment attribute whose every subscriber gets its own stream. A
     * value is made once per stream, so two subscribers get equal values that
     * are distinct instances, as two independent sources would deliver them.
     */
    static final class Feed {
        private final List<QueueStream<Value>> opened  = new CopyOnWriteArrayList<>();
        private volatile Supplier<Value>       current = () -> Value.of(0);

        synchronized Stream<Value> open() {
            val stream = new QueueStream<Value>();
            stream.put(current.get());
            opened.add(stream);
            return stream;
        }

        synchronized void emit(Supplier<Value> values) {
            current = values;
            for (val stream : opened) {
                stream.put(values.get());
            }
        }

        void emit(int value) {
            emit(() -> Value.of(value));
        }
    }

    @PolicyInformationPoint(name = "test")
    public static class TestPip {
        final Feed value  = new Feed();
        final Feed marker = new Feed();

        @EnvironmentAttribute
        public Stream<Value> value() {
            return value.open();
        }

        @EnvironmentAttribute
        public Stream<Value> marker() {
            return marker.open();
        }

        @Attribute
        public Stream<Value> echo(Value entity) {
            return Streams.just(Value.of(1));
        }

        @EnvironmentAttribute
        public Stream<Value> take(Value argument) {
            return Streams.just(Value.of(1));
        }

        @EnvironmentAttribute
        public Stream<Value> healthy() {
            return Streams.just(Value.of(1));
        }
    }

    private static final String HEALTHY_POLICY = """
            policy "healthy" permit action == "healthy"; <test.healthy> == 1;
            """;

    private static PDPComponents pdpWith(TestPip pip, @Nullable DecisionInterceptor interceptor, String policy) {
        var builder = PolicyDecisionPointBuilder.withDefaults().withFunctionLibrary(new DeepLibrary())
                .withPolicyInformationPoint(pip).withPolicies(policy, HEALTHY_POLICY);
        if (interceptor != null) {
            builder = builder.withDecisionInterceptor(interceptor);
        }
        return builder.build();
    }

    private static AuthorizationSubscription subscription(String action) {
        return AuthorizationSubscription.of("alice", action, BEYOND_EVERY_WALK);
    }

    /** Runs a call on a thread of its own, so that a hang shows as a timeout and an error as a result. */
    private static Object answerOf(Supplier<Object> call) throws InterruptedException {
        try (val executor = Executors.newVirtualThreadPerTaskExecutor()) {
            val future = executor.submit(call::get);
            try {
                return future.get(ANSWER_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                return e.getCause();
            } catch (TimeoutException e) {
                future.cancel(true);
                return e;
            }
        }
    }

    /** The marker of a decision is its last obligation, a number the test feeds through the marker attribute. */
    private static int markerOf(AuthorizationDecision decision) {
        int marker = -1;
        for (val obligation : decision.obligations()) {
            if (obligation instanceof NumberValue(var number)) {
                marker = number.intValue();
            }
        }
        return marker;
    }

    /**
     * Reads decisions until one carries the marker.
     *
     * @return the decision with the marker, or null if the stream ended or
     * none came in time
     */
    private static @Nullable AuthorizationDecision awaitMarker(Stream<AuthorizationDecision> stream, int marker)
            throws InterruptedException {
        return awaitFirst(stream, decision -> markerOf(decision) == marker);
    }

    /**
     * Reads decisions until one is of the given kind.
     *
     * @return the decision, or null if the stream ended or none came in time
     */
    private static @Nullable AuthorizationDecision awaitDecision(Stream<AuthorizationDecision> stream, Decision kind)
            throws InterruptedException {
        return awaitFirst(stream, decision -> decision.decision() == kind);
    }

    /**
     * Reads decisions until one is a PERMIT with exactly this obligation.
     *
     * @return the decision, or null if the stream ended or none came in time
     */
    private static @Nullable AuthorizationDecision awaitPermitWith(Stream<AuthorizationDecision> stream,
            Value obligation) throws InterruptedException {
        return awaitFirst(stream, decision -> decision.decision() == Decision.PERMIT
                && decision.obligations().size() == 1 && obligation.equals(decision.obligations().getFirst()));
    }

    /**
     * Whether a decision was made with the deep value, in a policy whose only
     * obligation tells whether the value is an object. Either the obligation
     * says so, or the deep value made the decision INDETERMINATE.
     */
    private static boolean isOfTheDeepValue(AuthorizationDecision decision) {
        return decision.decision() == Decision.INDETERMINATE || decision.obligations().contains(Value.TRUE);
    }

    /**
     * Reads decisions until one is wanted.
     *
     * @return the wanted decision, or null if the stream ended or none came in
     * time
     */
    private static @Nullable AuthorizationDecision awaitFirst(Stream<AuthorizationDecision> stream,
            Predicate<AuthorizationDecision> wanted) throws InterruptedException {
        val deadline = System.nanoTime() + ANSWER_TIMEOUT.toNanos();
        while (true) {
            val remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                return null;
            }
            final AuthorizationDecision decision;
            try {
                decision = stream.awaitNext(Duration.ofNanos(remaining));
            } catch (TimeoutException e) {
                return null;
            }
            if (decision == null || wanted.test(decision)) {
                return decision;
            }
        }
    }

    private static Object healthyAnswer(PDPComponents components) throws InterruptedException {
        return answerOf(() -> components.pdp().decideOnce(subscription("healthy")));
    }

    @Nested
    @DisplayName("A deep value a function returns in the middle of an evaluation")
    class FunctionValues {

        static List<Arguments> evaluationsThatWalkTheValue() {
            return List.of(arguments("an equality", "deep.object(resource) == deep.object(resource);"),
                    arguments("a membership", "deep.object(resource) in [deep.object(resource)];"),
                    arguments("a conversion to text", "standard.toString(deep.object(resource)) != \"\";"),
                    arguments("a recursive descent", "deep.object(resource)..k != [];"),
                    arguments("a filter", "(deep.object(resource) |- { @..k : filter.remove }) != 1;"),
                    arguments("an attribute argument", "<test.take(deep.object(resource))> == 1;"),
                    arguments("an attribute entity", "deep.object(resource).<test.echo> == 1;"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("evaluationsThatWalkTheValue")
        @DisplayName("is answered on both request kinds, and another subscription is still served")
        void whenAnEvaluationWalksADeepValueThenTheSubscriptionIsAnsweredAndOthersAreServed(String ignoredName,
                String body) throws Exception {
            val policy = "policy \"walk\" permit action == \"walk\"; " + body;
            try (val components = pdpWith(new TestPip(), null, policy)) {
                val once     = answerOf(() -> components.pdp().decideOnce(subscription("walk")));
                val streamed = answerOf(() -> {
                                 try (val stream = components.pdp().decide(subscription("walk"))) {
                                     return stream.awaitNext(ANSWER_TIMEOUT);
                                 } catch (Exception e) {
                                     return e;
                                 }
                             });
                assertThat(List.of(once, streamed))
                        .allSatisfy(answer -> assertThat(answer).isInstanceOf(AuthorizationDecision.class));
                assertThat(healthyAnswer(components)).isEqualTo(AuthorizationDecision.PERMIT);
                assertThat(UNCAUGHT).isEmpty();
            }
        }
    }

    @Nested
    @DisplayName("A deep value in the decision on its way to the subscriber")
    class DecisionStream {

        @Test
        @DisplayName("two deep obligations in a row give INDETERMINATE instead of ending the decision stream, a sound value is decided again")
        void whenTwoDeepObligationsFollowEachOtherThenTheStreamGoesOnAndRecovers() throws Exception {
            val pip    = new TestPip();
            val policy = """
                    policy "obligation" permit action == "obligation"; obligation <test.value>
                    """;
            try (val components = pdpWith(pip, null, policy);
                    val stream = components.pdp().decide(subscription("obligation"))) {
                val initial = awaitPermitWith(stream, Value.of(0));
                pip.value.emit(() -> deepObject(BEYOND_EVERY_WALK));
                // The second deep value must find the first one delivered. Decided together with it,
                // it would be compared with the sound decision before, which any stack can do.
                val firstDeep = awaitFirst(stream,
                        decision -> decision.obligations().stream().anyMatch(ObjectValue.class::isInstance));
                // The decision stream keeps only its latest decision. A further change before the
                // INDETERMINATE is taken would replace it, so the next change waits for it.
                pip.value.emit(() -> deepObject(BEYOND_EVERY_WALK));
                val uncomparable = awaitDecision(stream, Decision.INDETERMINATE);
                pip.value.emit(2);
                val recovered = awaitPermitWith(stream, Value.of(2));

                assertThat(Arrays.asList(initial, firstDeep)).doesNotContainNull();
                assertThat(uncomparable).as("decision when two decisions cannot be compared")
                        .isEqualTo(AuthorizationDecision.INDETERMINATE);
                assertThat(recovered).as("PERMIT with the sound value after two deep ones").isNotNull();
            }
        }
    }

    @Nested
    @DisplayName("A deep value that a decision interceptor reports")
    class ReportingInterceptor {

        static List<Arguments> reportingConfigurations() {
            return List.of(
                    arguments("trace", new ReportingDecisionInterceptor(false, true, false, false, false, false)),
                    arguments("pretty trace", new ReportingDecisionInterceptor(true, true, false, false, false, false)),
                    arguments("JSON report", new ReportingDecisionInterceptor(false, false, true, false, false, false)),
                    arguments("pretty JSON report",
                            new ReportingDecisionInterceptor(true, false, true, false, false, false)),
                    arguments("text report",
                            new ReportingDecisionInterceptor(false, false, false, true, false, false)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("reportingConfigurations")
        @DisplayName("answers a one-shot request with INDETERMINATE")
        void whenADeepObligationIsReportedThenTheOneShotRequestIsIndeterminate(String ignoredName,
                ReportingDecisionInterceptor interceptor) throws Exception {
            val policy = """
                    policy "deep" permit action == "deep"; obligation deep.object(resource)
                    """;
            try (val components = pdpWith(new TestPip(), interceptor, policy)) {
                val answer = answerOf(() -> components.pdp().decideOnce(subscription("deep")));

                assertThat(answer).isEqualTo(AuthorizationDecision.INDETERMINATE);
                assertThat(healthyAnswer(components)).isEqualTo(AuthorizationDecision.PERMIT);
            }
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("reportingConfigurations")
        @DisplayName("answers a streaming subscription with INDETERMINATE")
        void whenADeepObligationIsReportedThenTheStreamingSubscriptionIsIndeterminate(String ignoredName,
                ReportingDecisionInterceptor interceptor) throws Exception {
            val policy = """
                    policy "deep" permit action == "deep"; obligation deep.object(resource)
                    """;
            try (val components = pdpWith(new TestPip(), interceptor, policy);
                    val stream = components.pdp().decide(subscription("deep"))) {
                assertThat(stream.awaitNext(ANSWER_TIMEOUT)).isEqualTo(AuthorizationDecision.INDETERMINATE);
            }
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("reportingConfigurations")
        @DisplayName("does not leave a streaming subscription on its last decision when a sound value follows")
        void whenADeepAttributeValueIsReportedThenTheSubscriptionRecovers(String ignoredName,
                ReportingDecisionInterceptor interceptor) throws Exception {
            val pip    = new TestPip();
            val policy = """
                    policy "read" permit action == "read"; <test.value> != undefined; obligation deep.isObject(<test.value>)
                    """;
            try (val components = pdpWith(pip, interceptor, policy);
                    val stream = components.pdp().decide(subscription("read"))) {
                val initial = awaitPermitWith(stream, Value.FALSE);
                pip.value.emit(() -> deepObject(BEYOND_EVERY_WALK));
                val deep = awaitFirst(stream, DeeplyNestedValueContainmentTests::isOfTheDeepValue);
                pip.value.emit(2);
                val recovered = awaitPermitWith(stream, Value.FALSE);

                assertThat(initial).isNotNull();
                assertThat(deep).as("decision made with the deep value").isNotNull();
                assertThat(recovered).as("PERMIT for the sound value after the deep one").isNotNull();
            }
        }
    }

    private static List<LoggingEvent> warningsAndErrors() {
        return TestLoggerFactory.getAllLoggingEvents().stream()
                .filter(event -> event.getLevel() == Level.WARN || event.getLevel() == Level.ERROR).toList();
    }

    @Nested
    @DisplayName("A deep entity of an attribute in the attribute broker")
    class AttributeBroker {

        static List<Arguments> deepEntities() {
            return List.of(arguments(3_000), arguments(5_000), arguments(7_000), arguments(BEYOND_EVERY_WALK));
        }

        @MethodSource("deepEntities")
        @ParameterizedTest(name = "nested {0} levels, hashed by the source beforehand")
        @DisplayName("two subscriptions with equal deep entities from separate sources both recover with a sound value")
        void whenTwoSubscriptionsBindEqualDeepEntitiesThenBothRecover(int depth) throws Exception {
            val pip    = new TestPip();
            val policy = """
                    policy "entity" permit action == "entity"; var entity = <test.value[{fresh: true}]>; entity.<test.echo> == 1; obligation deep.isObject(entity)
                    """;
            try (val components = pdpWith(pip, null, policy);
                    val first = components.pdp().decide(subscription("entity"));
                    val second = components.pdp().decide(subscription("entity"))) {
                val initial = Arrays.asList(awaitPermitWith(first, Value.FALSE), awaitPermitWith(second, Value.FALSE));
                pip.value.emit(() -> hashedOnALargeStack(deepObject(depth)));
                val deep = Arrays.asList(awaitFirst(first, DeeplyNestedValueContainmentTests::isOfTheDeepValue),
                        awaitFirst(second, DeeplyNestedValueContainmentTests::isOfTheDeepValue));
                pip.value.emit(2);
                val recovered = Arrays.asList(awaitPermitWith(first, Value.FALSE),
                        awaitPermitWith(second, Value.FALSE));

                assertThat(initial).doesNotContainNull();
                assertThat(deep).as("decisions of both subscriptions made with the deep entity").doesNotContainNull();
                assertThat(recovered).as("PERMIT of both subscriptions for the sound value").doesNotContainNull();
                assertThat(UNCAUGHT).isEmpty();
            }
        }

        @Test
        @DisplayName("a deep entity the broker cannot compare is logged with the name of its attribute and without the value")
        void whenTheBrokerCannotCompareADeepEntityThenTheLogNamesTheAttributeWithoutTheValue() throws Exception {
            val pip    = new TestPip();
            val policy = """
                    policy "entity" permit action == "entity"; <test.value[{fresh: true}]>.<test.echo> == 1; obligation <test.marker>
                    """;
            try (val components = pdpWith(pip, null, policy);
                    val first = components.pdp().decide(subscription("entity"));
                    val second = components.pdp().decide(subscription("entity"))) {
                awaitMarker(first, 0);
                awaitMarker(second, 0);
                pip.value.emit(() -> hashedOnALargeStack(deepObject(BEYOND_EVERY_WALK)));

                // No decision shows that the broker has compared the deep entities. The broker compares
                // them only when it takes up the attribute dependencies of an evaluation, so the test
                // waits for the warning itself.
                await().atMost(ANSWER_TIMEOUT)
                        .untilAsserted(() -> assertThat(warningsAndErrors()).anySatisfy(
                                event -> assertThat(event.getFormattedMessage()).contains("test.echo", "test.value"))
                                .allSatisfy(event -> assertThat(event.getFormattedMessage())
                                        .doesNotContain("\"" + DEEP_MEMBER + "\"")));
            }
        }
    }
}
