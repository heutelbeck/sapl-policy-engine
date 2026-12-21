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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.DecisionInterceptor;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.pdp.SubscriptionLifecycleListener;
import io.sapl.api.pdp.TracedDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.api.stream.Stream;
import io.sapl.functions.DefaultFunctionBroker;
import io.sapl.pdp.configuration.PdpUpdateEvent;
import io.sapl.pdp.configuration.PdpVoterSource;
import io.sapl.pdp.plugins.MutablePluginsSource;
import io.sapl.pdp.plugins.PluginsBundle;
import io.sapl.util.ManualAttributeBroker;
import lombok.val;

@Timeout(20)
@DisplayName("Decision interceptors and lifecycle listeners follow the plugins of the deciding PDP")
class MultiplexingBlockingPolicyDecisionPointPluginChangeTests {

    private static final Duration                  LIMIT   = Duration.ofSeconds(5);
    private static final String                    ORDERS  = "orders";
    private static final String                    BILLING = "billing";
    private static final AuthorizationSubscription SUB     = AuthorizationSubscription.of("alice", "read", "archive");
    private static final PdpData                   NO_DATA = new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);

    private final DefaultFunctionBroker functionBroker = new DefaultFunctionBroker();
    private final List<String>          observers      = new CopyOnWriteArrayList<>();
    private final List<String>          lifecycle      = new CopyOnWriteArrayList<>();
    private final List<String>          subscribed     = new CopyOnWriteArrayList<>();
    private final List<String>          unsubscribed   = new CopyOnWriteArrayList<>();

    private MutablePluginsSource                    plugins;
    private PdpVoterSource                          source;
    private MultiplexingBlockingPolicyDecisionPoint pdp;

    @AfterEach
    void closeSources() {
        source.close();
        plugins.close();
    }

    private enum Request {
        DECIDE_ONCE,
        DECIDE,
        DECIDE_EACH,
        DECIDE_ALL
    }

    @EnumSource(Request.class)
    @ParameterizedTest(name = "Request: {0}")
    @DisplayName("A PDP still compiled with the previous plugins is observed by their interceptor only")
    void whenAPdpStillRunsOnThePreviousPluginsThenOnlyTheirInterceptorObservesIt(Request request) {
        val replacement = new PluginsBundle(functionBroker, List.of(interceptor("replacement")), List.of());
        start(new PluginsBundle(functionBroker, List.of(interceptor("previous")), List.of()));
        val pdpIds = List.of(ORDERS, BILLING);
        pdpIds.forEach(pdpId -> source.loadConfiguration(configuration(pdpId, "permit")));
        val observersDuringChange = new ArrayList<String>();
        val asked                 = new AtomicBoolean();
        for (val pdpId : pdpIds) {
            val notYetMigrated = pdpIds.get(1 - pdpIds.indexOf(pdpId));
            source.subscribeToUpdates(pdpId, event -> {
                if (event instanceof PdpUpdateEvent.Voter(var ignoredId, var compiled)
                        && compiled.plugins() == replacement && asked.compareAndSet(false, true)) {
                    observersDuringChange.addAll(observersOfFirstDecision(request, notYetMigrated));
                }
            });
        }

        plugins.publish(replacement);

        assertThat(observersDuringChange).isNotEmpty().containsOnly("previous");
        assertThat(observersOfFirstDecision(request, ORDERS)).isNotEmpty().containsOnly("replacement");
    }

    @ValueSource(booleans = { false, true })
    @ParameterizedTest(name = "Multi-subscription: {0}")
    @DisplayName("When the plugins of an open subscription change, the previous listeners see its end and the new ones its begin")
    void whenThePluginsOfAnOpenSubscriptionChangeThenEachListenerSeesBeginAndEnd(boolean multi) throws Exception {
        start(new PluginsBundle(functionBroker, List.of(), List.of(listener("previous"))));
        source.loadConfiguration(configuration(ORDERS, "permit"));
        val contained = multi ? 2 : 1;
        try (val decisions = open(multi)) {
            decisions.awaitNext(LIMIT);
            plugins.publish(new PluginsBundle(functionBroker, List.of(), List.of(listener("replacement"))));
            await().atMost(LIMIT).until(() -> Collections.frequency(lifecycle, "replacement begin") == contained);
        }
        await().atMost(LIMIT).until(() -> lifecycle.size() == 4 * contained);

        val expected = new ArrayList<String>();
        for (val event : List.of("previous begin", "previous end", "replacement begin", "replacement end")) {
            expected.addAll(Collections.nCopies(contained, event));
        }
        assertThat(lifecycle).containsExactlyElementsOf(expected);
        val ids = subscribed.subList(0, contained);
        assertThat(ids).doesNotHaveDuplicates();
        assertThat(List.of(unsubscribed.subList(0, contained), subscribed.subList(contained, 2 * contained),
                unsubscribed.subList(contained, 2 * contained)))
                .allSatisfy(announced -> assertThat(announced).containsExactlyInAnyOrderElementsOf(ids));
    }

    @Test
    @DisplayName("A listener that stays in the plugins sees neither an end nor a second begin at the change")
    void whenAListenerStaysInThePluginsThenTheChangeAnnouncesOnlyToTheAddedListener() throws Exception {
        val kept = listener("kept");
        start(new PluginsBundle(functionBroker, List.of(), List.of(kept)));
        source.loadConfiguration(configuration(ORDERS, "permit"));
        try (val decisions = pdp.decide(SUB, ORDERS)) {
            decisions.awaitNext(LIMIT);
            plugins.publish(new PluginsBundle(functionBroker, List.of(), List.of(kept, listener("added"))));
            await().atMost(LIMIT).until(() -> Collections.frequency(lifecycle, "added begin") == 1);
        }
        await().atMost(LIMIT).until(() -> lifecycle.size() == 4);

        assertThat(lifecycle).containsExactly("kept begin", "added begin", "kept end", "added end");
    }

    @Test
    @DisplayName("A new configuration with unchanged plugins announces nothing to the listeners")
    void whenTheConfigurationChangesWithUnchangedPluginsThenListenersSeeOneBeginAndOneEnd() throws Exception {
        start(new PluginsBundle(functionBroker, List.of(), List.of(listener("only"))));
        source.loadConfiguration(configuration(ORDERS, "permit"));
        try (val decisions = pdp.decide(SUB, ORDERS)) {
            decisions.awaitNext(LIMIT);
            source.loadConfiguration(configuration(ORDERS, "deny"));

            assertThat(decisions.awaitNext(LIMIT)).isEqualTo(AuthorizationDecision.DENY);
            assertThat(lifecycle).containsExactly("only begin");
        }
        await().atMost(LIMIT).until(() -> lifecycle.size() == 2);

        assertThat(lifecycle).containsExactly("only begin", "only end");
    }

    @Test
    @DisplayName("A one-time decision ends for the listeners that saw its begin when the plugins change meanwhile")
    void whenThePluginsChangeDuringAOneTimeDecisionThenTheSameListenersSeeItsEnd() {
        val replacement = new PluginsBundle(functionBroker, List.of(), List.of(listener("replacement")));
        start(new PluginsBundle(functionBroker, List.of(),
                List.of(listener("previous", () -> plugins.publish(replacement)))));
        source.loadConfiguration(configuration(ORDERS, "permit"));

        assertThat(pdp.decideOnce(SUB, ORDERS)).isEqualTo(AuthorizationDecision.PERMIT);

        assertThat(lifecycle).containsExactly("previous begin", "previous end");
    }

    @Test
    @DisplayName("Without a configuration for the PDP id the observers of the current plugins see the decision")
    void whenThePdpIdHasNoConfigurationThenTheCurrentPluginsObserveTheDecision() {
        start(new PluginsBundle(functionBroker, List.of(interceptor("current")), List.of(listener("current"))));

        assertThat(pdp.decideOnce(SUB, ORDERS)).isEqualTo(AuthorizationDecision.INDETERMINATE);

        assertThat(observers).containsExactly("current");
        assertThat(lifecycle).containsExactly("current begin", "current end");
    }

    private void start(PluginsBundle initial) {
        plugins = new MutablePluginsSource(initial);
        source  = new PdpVoterSource(plugins, Clock.systemUTC(), null);
        pdp     = new MultiplexingBlockingPolicyDecisionPoint(source, new ManualAttributeBroker(),
                new ThreadLocalRandomIdFactory());
    }

    private Stream<?> open(boolean multi) {
        if (multi) {
            return pdp.decideAll(twoSubscriptions(), ORDERS);
        }
        return pdp.decide(SUB, ORDERS);
    }

    private List<String> observersOfFirstDecision(Request request, String pdpId) {
        observers.clear();
        try {
            switch (request) {
            case DECIDE_ONCE -> pdp.decideOnce(SUB, pdpId);
            case DECIDE      -> awaitFirst(pdp.decide(SUB, pdpId));
            case DECIDE_EACH -> awaitFirst(pdp.decide(twoSubscriptions(), pdpId));
            case DECIDE_ALL  -> awaitFirst(pdp.decideAll(twoSubscriptions(), pdpId));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of("interrupted");
        } catch (TimeoutException e) {
            return List.of("no decision in time");
        }
        return List.copyOf(observers);
    }

    private static void awaitFirst(Stream<?> decisions) throws InterruptedException, TimeoutException {
        try (decisions) {
            decisions.awaitNext(LIMIT);
        }
    }

    private static MultiAuthorizationSubscription twoSubscriptions() {
        return new MultiAuthorizationSubscription().addSubscription("a", SUB).addSubscription("b", SUB);
    }

    private DecisionInterceptor interceptor(String name) {
        return (TracedDecision decision, Instant timestamp, String subscriptionId,
                AuthorizationSubscription subscription) -> observers.add(name);
    }

    private SubscriptionLifecycleListener listener(String name) {
        return listener(name, () -> {});
    }

    private SubscriptionLifecycleListener listener(String name, Runnable onBegin) {
        return new SubscriptionLifecycleListener() {
            @Override
            public void onSubscribe(String subscriptionId, AuthorizationSubscription subscription, String pdpId) {
                lifecycle.add(name + " begin");
                subscribed.add(subscriptionId);
                onBegin.run();
            }

            @Override
            public void onUnsubscribe(String subscriptionId) {
                lifecycle.add(name + " end");
                unsubscribed.add(subscriptionId);
            }
        };
    }

    private static PDPConfiguration configuration(String pdpId, String entitlement) {
        return new PDPConfiguration(pdpId, entitlement, CombiningAlgorithm.DEFAULT,
                List.of("policy \"access\" %s".formatted(entitlement)), NO_DATA);
    }

}
