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
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.AttributeAddress;
import lombok.val;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static io.sapl.attributes.repository.RegistryTestSupport.registryOf;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Stress tests for the PIP attribute broker. Self-contained (no external
 * infrastructure), runs under Surefire alongside the regular unit tests.
 * <p>
 * Scope, per dimension:
 * <ul>
 * <li>10 PIPs, each contributing 10 attributes (100 attributes total)</li>
 * <li>thousands of concurrent broker subscriptions</li>
 * <li>each subscription holds many attribute dependencies spread across PIPs</li>
 * <li>real PIP emissions driven by background virtual threads</li>
 * <li>hot swaps mid-flight</li>
 * <li>dep-set churn (listeners rotate their dep set)</li>
 * </ul>
 * <p>
 * Each test verifies a domain invariant under load rather than a specific
 * latency target. Correctness invariants prove themselves under chaos.
 * Performance numbers come from external load tools.
 */
@DisplayName("PolicyInformationPointAttributeBroker stress")
class PolicyInformationPointAttributeBrokerStressTests {

    private static final String PDP_ID = "test-pdp";

    private static final int NUMBER_OF_PIPS       = 10;
    private static final int SUBSCRIBERS_BASELINE = 2_000;
    private static final int SUBSCRIBERS_LARGE    = 10_000;
    private static final int DEPS_PER_SUBSCRIBER  = 8;
    private static final int EMITTER_THREADS      = 8;

    private static final Duration TEST_BUDGET    = Duration.ofSeconds(30);
    private static final Duration CHURN_DURATION = Duration.ofSeconds(5);

    private static final AttributeAccessContext EMPTY_CTX = new AttributeAccessContext(Value.EMPTY_OBJECT,
            Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);

    private PolicyInformationPointAttributeBroker broker;
    private List<StressPip>                       pips;

    @BeforeEach
    void setUp() {
        broker = new PolicyInformationPointAttributeBroker();
        pips   = loadFreshPipFleet();
    }

    @AfterEach
    void tearDown() {
        broker.close();
    }

    private List<StressPip> loadFreshPipFleet() {
        val fleet = List.of(new Pip00(), new Pip01(), new Pip02(), new Pip03(), new Pip04(), new Pip05(), new Pip06(),
                new Pip07(), new Pip08(), new Pip09());
        for (val pip : fleet) {
            broker.load(pip);
        }
        return new ArrayList<>(fleet);
    }

    @Test
    @DisplayName("baseline: thousands of subscriptions with many attribute dependencies each receive emissions from every PIP")
    void baselineThroughput() {
        val recorders = openSubscribers(SUBSCRIBERS_BASELINE);

        emitUntilEverySubscriberSees(recorders, Value.of("baseline"));

        closeAll(recorders);
        assertEveryPipReachedZeroLiveStreams();
    }

    @Test
    @DisplayName("scale: 10000 subscriptions tolerate concurrent emitter threads without deadlock")
    void highVolumeWithConcurrentEmitters() throws Exception {
        val recorders = openSubscribers(SUBSCRIBERS_LARGE);

        // Run the chaos storm for a fixed wall-clock window. The number of emissions
        // that fit inside this window is platform-dependent and irrelevant to the
        // contract. What the test verifies is (a) no deadlock under heavy concurrent
        // notifications, (b) graceful drain when the emitters are signalled to stop, and
        // (c) the deterministic coverage round below reaches every subscriber.
        val emitters = runEmittersFor(EMITTER_THREADS, CHURN_DURATION);
        assertThat(emitters.await(TEST_BUDGET.toSeconds(), TimeUnit.SECONDS))
                .as("emitter threads must drain after the storm window closes").isTrue();

        // After the storm every subscriber still receives a value that no emitter sent.
        emitUntilEverySubscriberSees(recorders, Value.of("after-storm"));

        closeAll(recorders);
    }

    @Test
    @DisplayName("swap under load: subscriptions survive replacing every PIP with a fresh instance")
    void hotSwapUnderLoad() throws Exception {
        val recorders = openSubscribers(SUBSCRIBERS_BASELINE);

        emitUntilEverySubscriberSees(recorders, Value.of("before-swap"));

        // Swap every PIP. Attribute subscriptions rebind to the new instance. Pair
        // old handle to fresh instance by namespace because broker.catalog()
        // returns an unordered Set.
        val byNamespace = new HashMap<String, PipHandle>();
        for (val h : broker.catalog()) {
            byNamespace.put(h.pipName(), h);
        }
        val freshFleet = List.of(new Pip00(), new Pip01(), new Pip02(), new Pip03(), new Pip04(), new Pip05(),
                new Pip06(), new Pip07(), new Pip08(), new Pip09());
        for (val pip : freshFleet) {
            val ns = pip.getClass().getAnnotation(PolicyInformationPoint.class).name();
            broker.swap(byNamespace.get(ns), pip);
        }
        pips = new ArrayList<>(freshFleet);

        // Only the fresh fleet can deliver this value.
        emitUntilEverySubscriberSees(recorders, Value.of("after-swap"));

        closeAll(recorders);
    }

    @Test
    @DisplayName("swap under load: PIPs swapped while emissions and dep-churn run leak nothing on evicted instances")
    void swapUnderConcurrentEmissionsAndChurn() throws Exception {
        // Track every instance the broker has ever served from, including the initial
        // fleet and every fresh one introduced by a swap. After all subscribers close,
        // each instance must have opens == closes (every slot it handed out got
        // released).
        val allInstances = new CopyOnWriteArrayList<StressPip>(pips);
        // The instance the catalog serves each namespace from, so that emissions reach the replacements.
        val serving   = new AtomicReferenceArray<StressPip>(pips.toArray(StressPip[]::new));
        val recorders = openChurningSubscribers(SUBSCRIBERS_BASELINE);

        val stop           = new AtomicBoolean();
        val swapFailures   = new AtomicLong();
        val swapsCompleted = new AtomicLong();

        val swapper = Thread.ofVirtual().name("stress-swapper").start(() -> {
            val rng = new Random(99);
            while (!stop.get()) {
                try {
                    val handles = new ArrayList<>(broker.catalog());
                    if (handles.isEmpty()) {
                        // Inherently time-based: paces the churn rate, there is no condition to await.
                        Thread.sleep(20);
                        continue;
                    }
                    val target = handles.get(rng.nextInt(handles.size()));
                    val fresh  = newInstanceFor(target.pipName());
                    broker.swap(target, fresh);
                    allInstances.add(fresh);
                    serving.set(indexOf(target.pipName()), fresh);
                    swapsCompleted.incrementAndGet();
                    // Inherently time-based: paces the churn rate between swaps, no condition to
                    // await.
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (RuntimeException e) {
                    swapFailures.incrementAndGet();
                }
            }
        });

        // Concurrent emissions for the whole duration of the swap cycles. The
        // broker uses a fair ReentrantLock so tight emit loops cannot starve the
        // swapper.
        val emitterDone = new CountDownLatch(EMITTER_THREADS);
        for (int t = 0; t < EMITTER_THREADS; t++) {
            val threadIndex = t;
            Thread.ofVirtual().name("stress-emit-swap-" + t).start(() -> {
                val  rng = new Random(3000L + threadIndex);
                long n   = 0;
                while (!stop.get()) {
                    val pip  = serving.get(rng.nextInt(NUMBER_OF_PIPS));
                    val attr = StressPip.ATTRIBUTES.get(rng.nextInt(StressPip.ATTRIBUTES.size()));
                    pip.emit(attr, Value.of(threadIndex * 1_000_000L + n));
                    n++;
                }
                emitterDone.countDown();
            });
        }

        // Stress duration: drive the swapper for a fixed wall-clock window. The number
        // of swaps that fit inside this window is platform-dependent and irrelevant to
        // the contract. What matters is that the swaps that did happen leave the
        // broker and every evicted PIP instance in a clean state (opens == closes).
        Thread.sleep(CHURN_DURATION.toMillis());
        stop.set(true);
        swapper.join(TEST_BUDGET.toMillis());
        assertThat(emitterDone.await(TEST_BUDGET.toSeconds(), TimeUnit.SECONDS))
                .as("emitter threads must drain inside the budget").isTrue();

        closeAll(recorders);

        try {
            Awaitility.await().atMost(TEST_BUDGET)
                    .until(() -> allInstances.stream().mapToLong(p -> p.opens() - p.closes()).sum() == 0);
        } catch (ConditionTimeoutException e) {
            val leaks = new ArrayList<String>();
            for (int i = 0; i < allInstances.size(); i++) {
                val instance = allInstances.get(i);
                val delta    = instance.opens() - instance.closes();
                if (delta != 0) {
                    leaks.add(String.format("idx=%d ns=%s opens=%d closes=%d delta=%d", i, instance.instanceTag(),
                            instance.opens(), instance.closes(), delta));
                }
            }
            throw new AssertionError(String.format("leak (swaps=%d, instances=%d): %s", swapsCompleted.get(),
                    allInstances.size(), leaks), e);
        }
        assertThat(swapFailures.get()).as("no swap should fail under load").isZero();
    }

    @Test
    @DisplayName("load/unload under load: the source flips cleanly between the attribute repository and PIPs")
    void loadUnloadFlipsBetweenRepositoryAndPipUnderLoad() throws Exception {
        // Swap to a broker that has an attribute repository so unmatched invocations
        // are served by it. Start with no PIPs loaded so every initial dep is
        // repository-backed.
        broker.close();
        val repository = new InMemoryAttributeRepository();
        broker = new PolicyInformationPointAttributeBroker(registryOf(repository));
        pips.clear();

        val recorders = openSubscribers(SUBSCRIBERS_BASELINE);

        val stop         = new AtomicBoolean();
        val loadFailures = new AtomicLong();
        val allInstances = new CopyOnWriteArrayList<StressPip>();
        // Maps namespace to its currently-loaded handle. Concurrent map because the
        // loader thread mutates it while the emitter thread reads it.
        val loaded = new ConcurrentHashMap<String, PipHandle>();

        val loader = Thread.ofVirtual().name("stress-load-cycle").start(() -> {
            val rng = new Random(33);
            while (!stop.get()) {
                try {
                    val pipIndex = rng.nextInt(NUMBER_OF_PIPS);
                    val ns       = namespaceFor(pipIndex);
                    val handle   = loaded.remove(ns);
                    if (handle != null) {
                        handle.unload();
                    } else {
                        val fresh = newInstanceFor(ns);
                        allInstances.add(fresh);
                        loaded.put(ns, broker.load(fresh));
                    }
                    // Inherently time-based: paces the load/unload churn rate, no condition to
                    // await.
                    Thread.sleep(40);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (RuntimeException e) {
                    loadFailures.incrementAndGet();
                }
            }
        });

        // Background: keep repository entries fresh for every invocation subscribers depend on.
        // Until a PIP is loaded for that invocation, this is the only value the subscriber sees.
        val repoPublisher = Thread.ofVirtual().name("stress-repo-pub").start(() -> {
            long n = 0;
            while (!stop.get()) {
                for (int pipIndex = 0; pipIndex < NUMBER_OF_PIPS; pipIndex++) {
                    for (val attr : StressPip.ATTRIBUTES) {
                        val fqn = fqn(pipIndex, attr);
                        repository.put(PDP_ID, AttributeAddress.fromInvocation(invocation(fqn)), Value.of("repo-" + n));
                    }
                }
                n++;
                try {
                    // Inherently time-based: paces the repository-refresh rate, no condition to
                    // await.
                    Thread.sleep(60);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        });

        // Background: emit from whichever PIPs are currently loaded.
        val emitterDone = new CountDownLatch(EMITTER_THREADS);
        for (int t = 0; t < EMITTER_THREADS; t++) {
            val threadIndex = t;
            Thread.ofVirtual().name("stress-pip-emit-" + t).start(() -> {
                val  rng = new Random(4000L + threadIndex);
                long n   = 0;
                while (!stop.get()) {
                    val instances = new ArrayList<>(loaded.keySet());
                    if (!instances.isEmpty()) {
                        val ns       = instances.get(rng.nextInt(instances.size()));
                        val instance = findInstance(allInstances, ns);
                        if (instance != null) {
                            val attr = StressPip.ATTRIBUTES.get(rng.nextInt(StressPip.ATTRIBUTES.size()));
                            instance.emit(attr, Value.of("pip-" + threadIndex + "-" + n));
                            n++;
                        }
                    }
                    try {
                        // Inherently time-based: paces the emitter rate, no condition to await.
                        Thread.sleep(15);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                emitterDone.countDown();
            });
        }

        // Stress duration: drive load/unload churn for a fixed wall-clock window.
        // The cycle count is platform-dependent. What the test pins is the final
        // correctness state: after unloading every PIP, all subscribers must observe
        // the repository sentinel for every dep. After reloading every PIP, all
        // subscribers must observe the PIP sentinel. No PIP instance leaks slots.
        Thread.sleep(CHURN_DURATION.toMillis());
        stop.set(true);
        loader.join(TEST_BUDGET.toMillis());
        repoPublisher.join(TEST_BUDGET.toMillis());
        assertThat(emitterDone.await(TEST_BUDGET.toSeconds(), TimeUnit.SECONDS))
                .as("emitter threads must drain inside the budget").isTrue();

        // Force terminal state: unload every PIP. Every attribute subscription should now
        // be repository-backed.
        for (val handle : loaded.values()) {
            handle.unload();
        }
        loaded.clear();

        // Publish a sentinel value to every repository key. Every subscriber must observe it for
        // every dep, proving the broker handed the unload-migrated attribute subscriptions
        // back to the attribute repository.
        val sentinelRepo = Value.of("FINAL-REPO");
        for (int pipIndex = 0; pipIndex < NUMBER_OF_PIPS; pipIndex++) {
            for (val attr : StressPip.ATTRIBUTES) {
                repository.put(PDP_ID, AttributeAddress.fromInvocation(invocation(fqn(pipIndex, attr))), sentinelRepo);
            }
        }
        Awaitility.await().atMost(TEST_BUDGET).untilAsserted(() -> {
            for (val rec : recorders) {
                for (val invocation : rec.attributeDependencies) {
                    assertThat(rec.latestValues.get(invocation))
                            .as("after unload every dep of a subscriber must observe the repository sentinel")
                            .isEqualTo(sentinelRepo);
                }
            }
        });

        // Now load every PIP and emit a distinctive value from each. Subscribers should
        // observe the PIP value, proving the broker promoted the repository-backed
        // attribute subscriptions to PIP-backed ones.
        val freshFleet = newFleet();
        allInstances.addAll(freshFleet);
        val finalHandles = new ArrayList<PipHandle>();
        for (val pip : freshFleet) {
            finalHandles.add(broker.load(pip));
        }
        val sentinelPip = Value.of("FINAL-PIP");
        Awaitility.await().atMost(TEST_BUDGET).untilAsserted(() -> {
            // The wrappers call the attribute finders on their own threads, so a stream may open after the load
            // returned.
            for (val pip : freshFleet) {
                pip.emitAll(sentinelPip);
            }
            for (val rec : recorders) {
                for (val invocation : rec.attributeDependencies) {
                    assertThat(rec.latestValues.get(invocation))
                            .as("after load every dep of a subscriber must observe the PIP sentinel")
                            .isEqualTo(sentinelPip);
                }
            }
        });

        closeAll(recorders);
        for (val h : finalHandles) {
            h.unload();
        }
        repository.close();

        assertThat(loadFailures.get()).as("no load/unload should fail under load").isZero();
        Awaitility.await().atMost(TEST_BUDGET).untilAsserted(() -> {
            for (val instance : allInstances) {
                assertThat(instance.opens() - instance.closes()).as("PIP instance %s leaked %d unclosed slots",
                        instance.instanceTag(), instance.opens() - instance.closes()).isZero();
            }
        });
    }

    @Test
    @DisplayName("dep-set churn: subscribers that rotate their attribute dependencies never stall, refcounts settle to zero on close")
    void dependencySetChurn() {
        val recorders = new ArrayList<ChurningRecorder>(SUBSCRIBERS_BASELINE);
        val handles   = new ArrayList<AttributeBroker.AttributeDependenciesSubscription>(SUBSCRIBERS_BASELINE);
        val rng       = new Random(42);

        for (int i = 0; i < SUBSCRIBERS_BASELINE; i++) {
            val initial = randomAttributeDependencies(rng, DEPS_PER_SUBSCRIBER);
            val rec     = new ChurningRecorder(initial, rng.nextLong());
            recorders.add(rec);
            handles.add(broker.open("churn-" + i, initial, rec));
        }

        // Each listener returns a freshly rotated set of attribute dependencies, so the broker
        // applies a change on every notification. Every single subscriber must be notified in
        // every round.
        for (int round = 0; round < 5; round++) {
            val roundValue = Value.of("round-" + round);
            val before     = recorders.stream().map(ChurningRecorder::notifications).toList();
            Awaitility.await().atMost(TEST_BUDGET).untilAsserted(() -> {
                // Dependencies taken up in this round open their streams later, so emit again.
                for (val pip : pips) {
                    pip.emitAll(roundValue);
                }
                for (int i = 0; i < recorders.size(); i++) {
                    assertThat(recorders.get(i).notifications()).as("subscriber churn-%d progresses", i)
                            .isGreaterThan(before.get(i));
                }
            });
        }

        for (val h : handles) {
            h.close();
        }

        // After every subscriber has released its attribute dependencies, no PIP should have lingering
        // attribute subscriptions.
        Awaitility.await().atMost(TEST_BUDGET).untilAsserted(() -> {
            for (val pip : pips) {
                assertThat(pip.liveStreamsTotal())
                        .as("PIP %s should have no live attribute subscriptions after close", pip.instanceTag())
                        .isZero();
            }
        });
    }

    // helpers ---------------------------------------------------------------

    private List<Recorder> openSubscribers(int count) {
        val rng       = new Random(7);
        val recorders = new ArrayList<Recorder>(count);
        for (int i = 0; i < count; i++) {
            val attributeDependencies = randomAttributeDependencies(rng, DEPS_PER_SUBSCRIBER);
            val rec                   = new Recorder(attributeDependencies);
            rec.subscription = broker.open("c-" + i, attributeDependencies, rec);
            recorders.add(rec);
        }
        return recorders;
    }

    private List<ChurningRecorder> openChurningSubscribers(int count) {
        val rng       = new Random(11);
        val recorders = new ArrayList<ChurningRecorder>(count);
        for (int i = 0; i < count; i++) {
            val attributeDependencies = randomAttributeDependencies(rng, DEPS_PER_SUBSCRIBER);
            val rec                   = new ChurningRecorder(attributeDependencies, rng.nextLong());
            rec.subscription = broker.open("cc-" + i, attributeDependencies, rec);
            recorders.add(rec);
        }
        return recorders;
    }

    private static String namespaceFor(int pipIndex) {
        return "p" + (pipIndex < 10 ? "0" + pipIndex : pipIndex);
    }

    private static String fqn(int pipIndex, String attribute) {
        return namespaceFor(pipIndex) + '.' + attribute;
    }

    private static StressPip newInstanceFor(String namespace) {
        val factory = PIP_FACTORIES.get(namespace);
        if (factory == null) {
            throw new IllegalArgumentException("Unknown stress PIP namespace: " + namespace);
        }
        return factory.get();
    }

    private static List<StressPip> newFleet() {
        val fleet = new ArrayList<StressPip>(NUMBER_OF_PIPS);
        for (int i = 0; i < NUMBER_OF_PIPS; i++) {
            fleet.add(newInstanceFor(namespaceFor(i)));
        }
        return fleet;
    }

    private static StressPip findInstance(List<StressPip> instances, String namespace) {
        // Walk in reverse so we pick the most recently registered instance for the
        // namespace: under cycling load/unload only that one is currently catalogued.
        for (int i = instances.size() - 1; i >= 0; i--) {
            val candidate = instances.get(i);
            if (candidate.instanceTag().equals(namespace)) {
                return candidate;
            }
        }
        return null;
    }

    private static final Map<String, Supplier<StressPip>> PIP_FACTORIES;
    static {
        val factories = new HashMap<String, Supplier<StressPip>>();
        factories.put("p00", Pip00::new);
        factories.put("p01", Pip01::new);
        factories.put("p02", Pip02::new);
        factories.put("p03", Pip03::new);
        factories.put("p04", Pip04::new);
        factories.put("p05", Pip05::new);
        factories.put("p06", Pip06::new);
        factories.put("p07", Pip07::new);
        factories.put("p08", Pip08::new);
        factories.put("p09", Pip09::new);
        PIP_FACTORIES = Map.copyOf(factories);
    }

    private Set<AttributeFinderInvocation> randomAttributeDependencies(Random rng, int count) {
        val invocations = new HashSet<AttributeFinderInvocation>(count);
        while (invocations.size() < count) {
            val pipIndex = rng.nextInt(NUMBER_OF_PIPS);
            val attrName = StressPip.ATTRIBUTES.get(rng.nextInt(StressPip.ATTRIBUTES.size()));
            val fqn      = "p" + (pipIndex < 10 ? "0" + pipIndex : pipIndex) + "." + attrName;
            invocations.add(invocation(fqn));
        }
        return invocations;
    }

    /**
     * Emits a value from every attribute of every PIP until every subscriber
     * holds it for each of its attribute dependencies. A stream may open after
     * the subscriber did, so the value is emitted again until it arrives.
     */
    private void emitUntilEverySubscriberSees(List<? extends Recorder> recorders, Value value) {
        Awaitility.await().atMost(TEST_BUDGET).untilAsserted(() -> {
            for (val pip : pips) {
                pip.emitAll(value);
            }
            for (val recorder : recorders) {
                for (val invocation : recorder.attributeDependencies) {
                    assertThat(recorder.latestValues.get(invocation)).as("value of %s", invocation.attributeName())
                            .isEqualTo(value);
                }
            }
        });
    }

    private static int indexOf(String namespace) {
        return Integer.parseInt(namespace.substring(1));
    }

    private CountDownLatch runEmittersFor(int threads, Duration window) {
        val done = new CountDownLatch(threads);
        val stop = new AtomicBoolean();
        Thread.ofVirtual().name("stress-emitter-stopper").start(() -> {
            try {
                // Inherently time-based: the stress window is a fixed duration, not a condition
                // to await.
                Thread.sleep(window.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            stop.set(true);
        });
        for (int t = 0; t < threads; t++) {
            val threadIndex = t;
            Thread.ofVirtual().name("stress-emitter-" + t).start(() -> {
                val  rng = new Random(1000L + threadIndex);
                long n   = 0;
                while (!stop.get()) {
                    val pip  = pips.get(rng.nextInt(pips.size()));
                    val attr = StressPip.ATTRIBUTES.get(rng.nextInt(StressPip.ATTRIBUTES.size()));
                    pip.emit(attr, Value.of(threadIndex * 1_000_000L + n));
                    n++;
                }
                done.countDown();
            });
        }
        return done;
    }

    private void closeAll(List<? extends Recorder> recorders) {
        for (val r : recorders) {
            r.subscription.close();
        }
    }

    private void assertEveryPipReachedZeroLiveStreams() {
        Awaitility.await().atMost(TEST_BUDGET).untilAsserted(() -> {
            for (val pip : pips) {
                assertThat(pip.liveStreamsTotal())
                        .as("PIP %s should have no live attribute subscriptions", pip.instanceTag()).isZero();
            }
        });
    }

    private static AttributeFinderInvocation invocation(String fqn) {
        return new AttributeFinderInvocation(PDP_ID, fqn, List.of(), new AttributeOptions(Duration.ofSeconds(10),
                Duration.ofSeconds(30), Duration.ofMillis(50), Duration.ZERO, 1L, false), EMPTY_CTX);
    }

    // recorder types --------------------------------------------------------

    private class Recorder implements AttributeBindingsListener {
        final Set<AttributeFinderInvocation>                       attributeDependencies;
        final AtomicInteger                                        notifications = new AtomicInteger();
        final Map<AttributeFinderInvocation, Value>                latestValues  = new ConcurrentHashMap<>();
        volatile AttributeBroker.AttributeDependenciesSubscription subscription;

        Recorder(Set<AttributeFinderInvocation> attributeDependencies) {
            this.attributeDependencies = attributeDependencies;
        }

        long notifications() {
            return notifications.get();
        }

        @Override
        public Set<AttributeFinderInvocation> onAttributeBindings(
                Map<AttributeFinderInvocation, AttributeBinding> attributeBindings) {
            notifications.incrementAndGet();
            attributeBindings.forEach((invocation, binding) -> latestValues.put(invocation, binding.value()));
            return attributeDependencies;
        }
    }

    /**
     * A subscriber whose attribute dependencies change with the values it
     * reads, as those of an evaluation do. The same values lead to the same
     * attribute dependencies, so it settles once the values stop changing.
     */
    private class ChurningRecorder extends Recorder {
        private final long seed;

        ChurningRecorder(Set<AttributeFinderInvocation> initial, long seed) {
            super(initial);
            this.seed = seed;
        }

        @Override
        public Set<AttributeFinderInvocation> onAttributeBindings(
                Map<AttributeFinderInvocation, AttributeBinding> attributeBindings) {
            notifications.incrementAndGet();
            val values = attributeBindings.values().stream().map(AttributeBinding::value).collect(Collectors.toSet());
            return randomAttributeDependencies(new Random(seed * 31 + values.hashCode()), DEPS_PER_SUBSCRIBER);
        }
    }

    // 10 namespaced PIPs ----------------------------------------------------

    @PolicyInformationPoint(name = "p00")
    public static final class Pip00 extends StressPip {
        public Pip00() {
            super("p00");
        }
    }

    @PolicyInformationPoint(name = "p01")
    public static final class Pip01 extends StressPip {
        public Pip01() {
            super("p01");
        }
    }

    @PolicyInformationPoint(name = "p02")
    public static final class Pip02 extends StressPip {
        public Pip02() {
            super("p02");
        }
    }

    @PolicyInformationPoint(name = "p03")
    public static final class Pip03 extends StressPip {
        public Pip03() {
            super("p03");
        }
    }

    @PolicyInformationPoint(name = "p04")
    public static final class Pip04 extends StressPip {
        public Pip04() {
            super("p04");
        }
    }

    @PolicyInformationPoint(name = "p05")
    public static final class Pip05 extends StressPip {
        public Pip05() {
            super("p05");
        }
    }

    @PolicyInformationPoint(name = "p06")
    public static final class Pip06 extends StressPip {
        public Pip06() {
            super("p06");
        }
    }

    @PolicyInformationPoint(name = "p07")
    public static final class Pip07 extends StressPip {
        public Pip07() {
            super("p07");
        }
    }

    @PolicyInformationPoint(name = "p08")
    public static final class Pip08 extends StressPip {
        public Pip08() {
            super("p08");
        }
    }

    @PolicyInformationPoint(name = "p09")
    public static final class Pip09 extends StressPip {
        public Pip09() {
            super("p09");
        }
    }
}
