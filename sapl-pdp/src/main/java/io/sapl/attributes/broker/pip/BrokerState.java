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

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.attributes.broker.repository.BindingStatus;
import io.sapl.attributes.broker.repository.RepositoryKey;
import io.sapl.attributes.broker.repository.RepositoryUpdate;
import io.sapl.attributes.broker.repository.SubscribedBinding;
import lombok.val;

/**
 * The state of the attribute broker: which attribute subscription serves which
 * invocation, what its source is, which subscriber depends on which attribute
 * subscription, and when a subscriber needs a notification.
 * <p>
 * The state is a state machine without a clock, a thread or a lock of its own.
 * Every method is one step: it takes what happened, changes the state, and
 * returns the {@link Effects} the broker carries out after it has released the
 * lock that guards the state. So no code of a PIP, of the attribute repository or
 * of a subscriber ever runs inside a step, and nobody waits inside a step.
 * <p>
 * Whether something that comes back from outside still applies is decided by one
 * number: the generation of an attribute subscription counts its sources. What a
 * source of an earlier generation reports is ignored.
 */
final class BrokerState {

    static final String ERROR_DEPENDENCY_CYCLE = "Cyclic attribute dependency detected: the attribute depends on its own value.";
    static final String ERROR_BROKER_CLOSED    = "Cannot open a subscription: the attribute broker is closed.";

    private final boolean                                                                     hasRepository;
    private final Function<AttributeFinderInvocation, @Nullable AttributeFinderSpecification> resolve;

    private final Map<Long, AttributeSubscriptionState>      attributeSubscriptions = new HashMap<>();
    private final Map<AttributeFinderInvocation, List<Long>> byInvocationKey        = new HashMap<>();
    private final Map<Long, SubscriberState>                 subscribers            = new LinkedHashMap<>();
    // What the broker holds of the repository.
    private final Map<RepositoryKey, Set<Long>> byRepositoryKey = new HashMap<>();
    private final Set<Long>                     joining         = new HashSet<>();
    private final TreeMap<Long, ArrivedUpdate>  earlyUpdates    = new TreeMap<>();
    private long                                appliedUpdates;
    // Counts everything that needs a number of its own.
    private long    numbered;
    private boolean closed;

    /**
     * @param hasRepository whether an attribute repository serves the invocations
     * no PIP serves
     * @param resolve the attribute finder that serves an invocation according to
     * the catalog of loaded PIPs, or {@code null} if none does
     */
    BrokerState(boolean hasRepository,
            Function<AttributeFinderInvocation, @Nullable AttributeFinderSpecification> resolve) {
        this.hasRepository = hasRepository;
        this.resolve       = resolve;
    }

    /** What the broker carries out after a step, outside the lock. */
    static final class Effects {
        // What the step let go of. It is closed first.
        final List<AutoCloseable> released = new ArrayList<>();
        // The PIP sources to connect and follow from now on.
        final List<SourceStart> start = new ArrayList<>();
        // The grace periods to wait for.
        final List<GraceStart> grace = new ArrayList<>();
        // The keys to subscribe at the repository.
        final List<KeySubscription> subscribe = new ArrayList<>();
        // The keys whose subscription at the repository is taken back.
        final List<RepositoryKey> unsubscribe = new ArrayList<>();
        // The subscribers a notification is needed for.
        final List<Long> notify = new ArrayList<>();

        /** Adds what another step leads to, so that both are carried out together. */
        void include(Effects other) {
            released.addAll(other.released);
            start.addAll(other.start);
            grace.addAll(other.grace);
            subscribe.addAll(other.subscribe);
            unsubscribe.addAll(other.unsubscribe);
            for (val id : other.notify) {
                if (!notify.contains(id)) {
                    notify.add(id);
                }
            }
        }
    }

    /**
     * A PIP source to connect and follow.
     *
     * @param attributeSubscriptionId the attribute subscription it feeds
     * @param generation tells this source from the one before and after it
     * @param specification the attribute finder
     * @param invocation the invocation key
     * @param retained whether the attribute subscription holds a value of an
     * earlier source, which stays until this source delivers a value
     * @param running the handle that stops the source when it is released
     */
    record SourceStart(
            long attributeSubscriptionId,
            long generation,
            AttributeFinderSpecification specification,
            AttributeFinderInvocation invocation,
            boolean retained,
            Running running) {}

    /**
     * A grace period to wait for.
     *
     * @param attributeSubscriptionId the attribute subscription nobody depends on
     * @param timer tells this grace period from an earlier one
     * @param period how long to wait
     * @param running the handle that ends the wait when it is released
     */
    record GraceStart(long attributeSubscriptionId, long timer, Duration period, Running running) {}

    /**
     * A key to subscribe at the repository.
     *
     * @param attributeSubscriptionId the attribute subscription the key serves
     * @param generation tells this source from the one before and after it
     * @param key the key
     */
    record KeySubscription(long attributeSubscriptionId, long generation, RepositoryKey key) {}

    /**
     * What a notification hands to the listener of a subscriber.
     *
     * @param listener the listener
     * @param bindings the attribute bindings captured for this notification
     * @param origin the attribute subscription whose source opened the
     * subscriber, or {@code null} if no source did
     */
    record Notification(
            AttributeBindingsListener listener,
            Map<AttributeFinderInvocation, AttributeBinding> bindings,
            @Nullable Long origin) {}

    /**
     * Something that runs outside the state and can be stopped: a source that is
     * followed, or the wait for a grace period. The state creates the handle
     * within a step, the broker attaches what runs, and releasing the handle stops
     * it, also when it is released before anything was attached.
     */
    static final class Running implements AutoCloseable {
        private @Nullable AutoCloseable attached;
        private boolean                 released;

        /** Attaches what runs. If the handle is released already, it is stopped at once. */
        void attach(AutoCloseable running) {
            boolean stopNow;
            synchronized (this) {
                stopNow = released;
                if (!stopNow) {
                    attached = running;
                }
            }
            if (stopNow) {
                stop(running);
            }
        }

        synchronized boolean isReleased() {
            return released;
        }

        @Override
        public void close() {
            AutoCloseable toStop;
            synchronized (this) {
                released = true;
                toStop   = attached;
                attached = null;
            }
            if (toStop != null) {
                stop(toStop);
            }
        }

        private static void stop(AutoCloseable running) {
            try {
                running.close();
            } catch (Exception ignored) {
                // What is stopped is best effort. A source that fails to stop is abandoned.
            }
        }
    }

    private record ArrivedUpdate(RepositoryUpdate update, Instant observedAt) {}

    private record SequencedBinding(AttributeBinding binding, long sequence) {}

    /** What feeds an attribute subscription. */
    private sealed interface Source {
        record Pip(AttributeFinderSpecification specification) implements Source {}

        record Nothing() implements Source {}
    }

    /** The attribute repository as what feeds an attribute subscription, with what the broker holds of its key. */
    private static final class RepositorySource implements Source {
        final RepositoryKey key;
        // What the repository holds for the key, to tell a new binding from an unchanged one.
        @Nullable
        BindingStatus status;
        // The number of the update the status stems from.
        long sequence;
        // What the repository told when the key was subscribed, until every update up to its number is applied.
        @Nullable
        SubscribedBinding joined;
        // When what the repository told arrived at the broker.
        Instant joinedAt = Instant.EPOCH;
        // The repository has subscribed the key, so the subscription has to be taken back.
        boolean subscribed;

        RepositorySource(RepositoryKey key) {
            this.key = key;
        }
    }

    private static final Source NOTHING = new Source.Nothing();

    private static final class AttributeSubscriptionState {
        final AttributeFinderInvocation invocation;
        Source                          source = NOTHING;
        // Counts the sources that have fed this attribute subscription.
        long             generation;
        @Nullable
        SequencedBinding binding;
        long             bindingSequences;
        // The binding stems from the source before this one and is kept until this one delivers.
        boolean retained;
        // How many attribute dependencies of each subscriber this serves.
        final Map<Long, Integer> subscribers = new LinkedHashMap<>();
        // Holds the error of a dependency cycle and never gets a source.
        boolean holdsDependencyCycleError;
        // What follows the PIP source.
        @Nullable
        Running running;
        // The grace period that runs since the last subscriber left, by its number.
        long    graceTimer;
        @Nullable
        Running grace;

        AttributeSubscriptionState(AttributeFinderInvocation invocation) {
            this.invocation = invocation;
        }

        void bind(Value value, Instant timestamp) {
            bindingSequences++;
            binding  = new SequencedBinding(new AttributeBinding(value, timestamp), bindingSequences);
            retained = false;
        }
    }

    private static final class SubscriberState {
        final String                    name;
        final AttributeBindingsListener listener;
        // The attribute subscription whose source opened this subscriber, or null.
        final @Nullable Long                       origin;
        Set<AttributeFinderInvocation>             attributeDependencies  = Set.of();
        final Map<AttributeFinderInvocation, Long> attributeSubscriptions = new HashMap<>();
        // The binding of each invocation a notification of this subscriber has captured.
        final Map<AttributeFinderInvocation, Long> deliveredBindings = new HashMap<>();
        // The notifications of this subscriber are claimed: someone runs them until none is needed.
        boolean notifying;

        SubscriberState(String name, AttributeBindingsListener listener, @Nullable Long origin) {
            this.name     = name;
            this.listener = listener;
            this.origin   = origin;
        }
    }

    /**
     * What opening a subscriber leads to.
     *
     * @param subscriberId the number of the subscriber
     * @param effects what the broker carries out
     */
    record Opened(long subscriberId, Effects effects) {}

    /**
     * Opens a subscriber.
     *
     * @param name the id of the authorization subscription, for log messages
     * @param attributeDependencies the initial attribute dependencies
     * @param listener the listener of the subscriber
     * @param origin the attribute subscription whose source opens this
     * subscriber, or {@code null} if no source does
     * @param now the time
     * @return the number of the subscriber and what the broker carries out
     * @throws IllegalStateException if the broker is closed
     */
    Opened open(String name, Set<AttributeFinderInvocation> attributeDependencies, AttributeBindingsListener listener,
            @Nullable Long origin, Instant now) {
        if (closed) {
            throw new IllegalStateException(ERROR_BROKER_CLOSED);
        }
        val effects    = new Effects();
        val id         = nextNumber();
        val subscriber = new SubscriberState(name, listener, origin);
        subscribers.put(id, subscriber);
        applyAttributeDependencies(id, subscriber, attributeDependencies, now, effects);
        requestNotification(id, effects);
        return new Opened(id, effects);
    }

    /** Closes a subscriber. Closing one that is closed does nothing. */
    Effects closeSubscriber(long id) {
        val effects    = new Effects();
        val subscriber = subscribers.remove(id);
        if (subscriber != null) {
            for (val attributeSubscriptionId : subscriber.attributeSubscriptions.values()) {
                detach(attributeSubscriptionId, id, effects);
            }
        }
        return effects;
    }

    /** The name of a subscriber that is open, or {@code null}. */
    @Nullable
    String subscriberName(long id) {
        val subscriber = subscribers.get(id);
        return subscriber == null ? null : subscriber.name;
    }

    /**
     * Claims the notifications of a subscriber and hands out its listener and the
     * attribute bindings of the notification that is needed. Whoever gets a
     * notification runs every further one, with {@code holdsClaim} set, until none
     * is needed, which ends the claim. Whoever does not hold the claim gets no
     * notification while another one holds it: that one captures every binding
     * that is in place by then.
     *
     * @return the notification, or {@code null} if none is needed or another one
     * holds the claim
     */
    @Nullable
    Notification startNotification(long id, boolean holdsClaim) {
        val subscriber = subscribers.get(id);
        if (subscriber == null || subscriber.notifying && !holdsClaim) {
            return null;
        }
        subscriber.notifying = needsNotification(subscriber);
        if (!subscriber.notifying) {
            return null;
        }
        val bindings = HashMap
                .<AttributeFinderInvocation, AttributeBinding>newHashMap(subscriber.attributeDependencies.size());
        for (val invocation : subscriber.attributeDependencies) {
            val current = bindingOf(subscriber, invocation);
            if (current != null) {
                bindings.put(invocation, current.binding());
                subscriber.deliveredBindings.put(invocation, current.sequence());
            }
        }
        return new Notification(subscriber.listener, Map.copyOf(bindings), subscriber.origin);
    }

    /**
     * Takes over the attribute dependencies a listener returned. A notification
     * that returned nothing, or no attribute dependency, changes nothing. The
     * claim stays with whoever ran the notification.
     */
    Effects finishNotification(long id, @Nullable Set<AttributeFinderInvocation> wanted, Instant now) {
        val effects    = new Effects();
        val subscriber = subscribers.get(id);
        if (subscriber != null && wanted != null && !wanted.isEmpty()
                && !wanted.equals(subscriber.attributeDependencies)) {
            applyAttributeDependencies(id, subscriber, wanted, now, effects);
        }
        return effects;
    }

    /**
     * Takes over a value the PIP source of an attribute subscription delivers. A
     * value of a source that does not feed the attribute subscription any more is
     * ignored.
     */
    Effects accept(long attributeSubscriptionId, long generation, Value value, Instant now) {
        val effects               = new Effects();
        val attributeSubscription = attributeSubscriptions.get(attributeSubscriptionId);
        if (attributeSubscription == null || attributeSubscription.generation != generation) {
            return effects;
        }
        attributeSubscription.bind(value, now);
        requestNotifications(attributeSubscriptionId, effects);
        return effects;
    }

    /**
     * A source that could not be connected is not a reason to end a subscription.
     * The attribute subscription is left without a source and holds the failure
     * as an error value, until the catalog names a source for it again.
     */
    Effects sourceFailed(long attributeSubscriptionId, long generation, Value failure, Instant now) {
        val effects               = new Effects();
        val attributeSubscription = attributeSubscriptions.get(attributeSubscriptionId);
        if (attributeSubscription == null || attributeSubscription.generation != generation) {
            return effects;
        }
        detachSource(attributeSubscriptionId, effects);
        attributeSubscription.generation++;
        attributeSubscription.source = NOTHING;
        attributeSubscription.bind(failure, now);
        requestNotifications(attributeSubscriptionId, effects);
        return effects;
    }

    /** Ends the grace period of an attribute subscription nobody has depended on since it began. */
    Effects graceElapsed(long attributeSubscriptionId, long timer) {
        val effects               = new Effects();
        val attributeSubscription = attributeSubscriptions.get(attributeSubscriptionId);
        if (attributeSubscription != null && attributeSubscription.subscribers.isEmpty()
                && attributeSubscription.grace != null && attributeSubscription.graceTimer == timer) {
            removeAttributeSubscription(attributeSubscriptionId, effects);
        }
        return effects;
    }

    /**
     * After a change of the catalog, moves every attribute subscription to what
     * serves it now. An attribute subscription a PIP serves stays with it while
     * that PIP is loaded. One without a PIP moves only to a PIP.
     */
    Effects catalogChanged(Instant now) {
        val effects = new Effects();
        for (val id : List.copyOf(attributeSubscriptions.keySet())) {
            val attributeSubscription = attributeSubscriptions.get(id);
            if (attributeSubscription.holdsDependencyCycleError) {
                continue;
            }
            val desired = resolve.apply(attributeSubscription.invocation);
            val current = attributeSubscription.source instanceof Source.Pip(var specification) ? specification : null;
            if (desired != current) {
                detachSource(id, effects);
                attachSource(id, desired, now, effects);
                requestNotifications(id, effects);
            }
        }
        return effects;
    }

    /**
     * Takes over that the repository answered the subscription of a key, so it
     * has subscribed the key. From then on the subscription is taken back when
     * its source ends or the broker closes, also before what the repository told
     * is taken over. A subscription that is not needed any more is taken back at
     * once.
     */
    Effects repositoryKeyAnswered(KeySubscription subscription) {
        val effects = new Effects();
        val source  = repositorySourceOf(subscription);
        if (source == null) {
            effects.unsubscribe.add(subscription.key());
        } else {
            source.subscribed = true;
        }
        return effects;
    }

    /**
     * Takes over what the repository told when a key was subscribed. The binding
     * holds once every update up to its number is applied. Until then the
     * attribute subscription keeps what it has. The subscription itself is taken
     * back by whoever ends its source, see
     * {@link #repositoryKeyAnswered(KeySubscription)}.
     */
    Effects repositoryKeySubscribed(KeySubscription subscription, SubscribedBinding subscribed, Instant now) {
        val effects = new Effects();
        val source  = repositorySourceOf(subscription);
        if (source == null) {
            return effects;
        }
        val id = subscription.attributeSubscriptionId();
        source.joined   = subscribed;
        source.joinedAt = now;
        val changed = join(id, appliedUpdates);
        if (source.joined != null) {
            joining.add(id);
        }
        if (changed) {
            requestNotifications(id, effects);
        }
        return effects;
    }

    /**
     * A key that could not be subscribed, because the repository failed against
     * its contract, makes its invocation an error until a PIP serves it.
     */
    Effects repositoryKeyFailed(KeySubscription subscription, Value failure, Instant now) {
        if (repositorySourceOf(subscription) == null) {
            return new Effects();
        }
        return sourceFailed(subscription.attributeSubscriptionId(), subscription.generation(), failure, now);
    }

    /**
     * Takes over an update the repository tells. Updates are applied in the order
     * of their numbers. One that arrives early waits for the ones before it. All
     * bindings of one update are in place before a notification can capture any
     * of them.
     */
    Effects applyRepositoryUpdate(RepositoryUpdate update, Instant now) {
        val effects = new Effects();
        if (closed || update.sequence() <= appliedUpdates) {
            return effects;
        }
        earlyUpdates.put(update.sequence(), new ArrivedUpdate(update, now));
        val changed = new HashSet<Long>();
        var next    = earlyUpdates.remove(appliedUpdates + 1);
        while (next != null) {
            appliedUpdates++;
            apply(next.update(), next.observedAt(), changed);
            next = earlyUpdates.remove(appliedUpdates + 1);
        }
        for (val id : changed) {
            requestNotifications(id, effects);
        }
        return effects;
    }

    /** Closes the broker: every subscriber and every attribute subscription is let go of. */
    Effects close() {
        val effects = new Effects();
        closed = true;
        subscribers.clear();
        byInvocationKey.clear();
        for (val attributeSubscription : attributeSubscriptions.values()) {
            if (attributeSubscription.source instanceof RepositorySource repository && repository.subscribed) {
                effects.unsubscribe.add(repository.key);
            }
            release(attributeSubscription.running, effects);
            release(attributeSubscription.grace, effects);
        }
        attributeSubscriptions.clear();
        byRepositoryKey.clear();
        joining.clear();
        earlyUpdates.clear();
        return effects;
    }

    boolean isClosed() {
        return closed;
    }

    /** How many attribute subscriptions there are right now, those in their grace period included. */
    int attributeSubscriptionCount() {
        return attributeSubscriptions.size();
    }

    private long nextNumber() {
        numbered++;
        return numbered;
    }

    private static void release(@Nullable Running running, Effects effects) {
        if (running != null) {
            effects.released.add(running);
        }
    }

    @Nullable
    private SequencedBinding bindingOf(SubscriberState subscriber, AttributeFinderInvocation invocation) {
        val id                    = subscriber.attributeSubscriptions.get(invocation);
        val attributeSubscription = id == null ? null : attributeSubscriptions.get(id);
        return attributeSubscription == null ? null : attributeSubscription.binding;
    }

    /**
     * Takes over the attribute dependencies of a subscriber: invocations that are
     * new get an attribute subscription, invocations that are gone are released
     * for this subscriber.
     */
    private void applyAttributeDependencies(long id, SubscriberState subscriber, Set<AttributeFinderInvocation> wanted,
            Instant now, Effects effects) {
        // An invocation that asks for a fresh attribute subscription comes first, so that one
        // with the same key that does not ask for it shares the new one.
        for (val fresh : List.of(true, false)) {
            for (val invocation : wanted) {
                if (invocation.options().fresh() == fresh
                        && !subscriber.attributeSubscriptions.containsKey(invocation)) {
                    val attributeSubscriptionId = attributeSubscriptionFor(subscriber, invocation, now, effects);
                    attributeSubscriptions.get(attributeSubscriptionId).subscribers.merge(id, 1, Integer::sum);
                    subscriber.attributeSubscriptions.put(invocation, attributeSubscriptionId);
                }
            }
        }
        for (val invocation : List.copyOf(subscriber.attributeSubscriptions.keySet())) {
            if (!wanted.contains(invocation)) {
                subscriber.deliveredBindings.remove(invocation);
                detach(subscriber.attributeSubscriptions.remove(invocation), id, effects);
            }
        }
        subscriber.attributeDependencies = Set.copyOf(wanted);
    }

    /**
     * The attribute subscription that serves an invocation. An invocation that
     * asks for a fresh one and is served by a PIP never shares one, so a new
     * wrapper of the attribute finder is made for it. Any other invocation shares
     * one with the same key, by preference the one its subscriber depends on
     * already. One in its grace period is taken up again. At the attribute
     * repository fresh has no meaning, so every invocation with the same key
     * shares one attribute subscription there. An invocation that would make an
     * attribute depend on its own value gets an attribute subscription of its own
     * that holds an error value.
     */
    private long attributeSubscriptionFor(SubscriberState subscriber, AttributeFinderInvocation invocation, Instant now,
            Effects effects) {
        val key = invocationKey(invocation);
        if (closesADependencyCycle(subscriber, key)) {
            return dependencyCycle(key, now);
        }
        val desired = resolve.apply(key);
        val shared  = byInvocationKey.get(key);
        val isFresh = invocation.options().fresh() && desired != null;
        if (!isFresh && shared != null && !shared.isEmpty()) {
            val id                    = sharedBy(subscriber, shared);
            val attributeSubscription = attributeSubscriptions.get(id);
            release(attributeSubscription.grace, effects);
            attributeSubscription.grace = null;
            return id;
        }
        val id = nextNumber();
        attributeSubscriptions.put(id, new AttributeSubscriptionState(key));
        byInvocationKey.computeIfAbsent(key, absent -> new ArrayList<>()).add(id);
        attachSource(id, desired, now, effects);
        return id;
    }

    /**
     * The attribute subscription to share: the one the subscriber depends on
     * already, so that it sees one attribute binding for the key, otherwise the
     * first.
     */
    private static long sharedBy(SubscriberState subscriber, List<Long> shared) {
        for (val id : shared) {
            if (subscriber.attributeSubscriptions.containsValue(id)) {
                return id;
            }
        }
        return shared.getFirst();
    }

    /**
     * Whether a subscriber that was opened by a source would depend on its own
     * result through an invocation with this key. A subscriber feeds the
     * attribute subscription whose source opened it, and an attribute
     * subscription feeds every subscriber that depends on it. What an invocation
     * is about decides, not its options, so that neither asking for a fresh
     * attribute subscription nor other options hide a dependency cycle.
     */
    private boolean closesADependencyCycle(SubscriberState subscriber, AttributeFinderInvocation key) {
        if (subscriber.origin == null) {
            return false;
        }
        val fed     = new HashSet<Long>();
        val pending = new ArrayDeque<Long>();
        pending.add(subscriber.origin);
        while (!pending.isEmpty()) {
            val current               = pending.poll();
            val attributeSubscription = attributeSubscriptions.get(current);
            if (attributeSubscription == null || !fed.add(current)) {
                continue;
            }
            if (isAboutTheSame(attributeSubscription.invocation, key)) {
                return true;
            }
            for (val dependent : attributeSubscription.subscribers.keySet()) {
                val dependentSubscriber = subscribers.get(dependent);
                if (dependentSubscriber != null && dependentSubscriber.origin != null) {
                    pending.add(dependentSubscriber.origin);
                }
            }
        }
        return false;
    }

    /**
     * Whether two invocations are about the same: the same PDP id, attribute
     * name, entity, arguments and access context, whatever their options.
     */
    private static boolean isAboutTheSame(AttributeFinderInvocation one, AttributeFinderInvocation other) {
        return one.pdpId().equals(other.pdpId()) && one.attributeName().equals(other.attributeName())
                && Objects.equals(one.entity(), other.entity()) && one.arguments().equals(other.arguments())
                && one.ctx().equals(other.ctx());
    }

    /** An attribute subscription of its own, without a source, that holds the error of a dependency cycle. */
    private long dependencyCycle(AttributeFinderInvocation key, Instant now) {
        val id                    = nextNumber();
        val attributeSubscription = new AttributeSubscriptionState(key);
        attributeSubscription.holdsDependencyCycleError = true;
        attributeSubscription.bind(Value.error(ERROR_DEPENDENCY_CYCLE), now);
        attributeSubscriptions.put(id, attributeSubscription);
        // It is shared with nobody, so it is not listed under its invocation key.
        return id;
    }

    /**
     * Lets what the catalog names feed an attribute subscription. The binding it
     * has stays until a PIP delivers. The repository and the absence of every
     * source bind at once.
     */
    private void attachSource(long id, @Nullable AttributeFinderSpecification desired, Instant now, Effects effects) {
        val attributeSubscription = attributeSubscriptions.get(id);
        attributeSubscription.generation++;
        if (desired != null) {
            val running = new Running();
            attributeSubscription.source   = new Source.Pip(desired);
            attributeSubscription.running  = running;
            attributeSubscription.retained = attributeSubscription.binding != null;
            effects.start.add(new SourceStart(id, attributeSubscription.generation, desired,
                    attributeSubscription.invocation, attributeSubscription.retained, running));
        } else if (hasRepository) {
            val repository = new RepositorySource(RepositoryKey.fromInvocation(attributeSubscription.invocation));
            attributeSubscription.source   = repository;
            attributeSubscription.retained = false;
            byRepositoryKey.computeIfAbsent(repository.key, absent -> new HashSet<>()).add(id);
            effects.subscribe.add(new KeySubscription(id, attributeSubscription.generation, repository.key));
        } else {
            attributeSubscription.source = NOTHING;
            attributeSubscription.bind(Value.UNDEFINED, now);
        }
    }

    /** Ends what feeds an attribute subscription, without touching its binding. */
    private void detachSource(long id, Effects effects) {
        val attributeSubscription = attributeSubscriptions.get(id);
        if (attributeSubscription == null) {
            return;
        }
        release(attributeSubscription.running, effects);
        attributeSubscription.running = null;
        if (attributeSubscription.source instanceof RepositorySource repository) {
            val sharing = byRepositoryKey.get(repository.key);
            if (sharing != null && sharing.remove(id) && sharing.isEmpty()) {
                byRepositoryKey.remove(repository.key);
            }
            joining.remove(id);
            if (repository.subscribed) {
                effects.unsubscribe.add(repository.key);
            }
        }
    }

    /**
     * Takes an attribute dependency of a subscriber off its attribute
     * subscription. An attribute subscription nobody depends on any more is kept
     * for the grace period or removed.
     */
    private void detach(long attributeSubscriptionId, long subscriberId, Effects effects) {
        val attributeSubscription = attributeSubscriptions.get(attributeSubscriptionId);
        if (attributeSubscription == null) {
            return;
        }
        attributeSubscription.subscribers.computeIfPresent(subscriberId, (id, count) -> count > 1 ? count - 1 : null);
        if (!attributeSubscription.subscribers.isEmpty()) {
            return;
        }
        val sharing = byInvocationKey.get(attributeSubscription.invocation);
        val isAlone = sharing != null && sharing.size() == 1 && sharing.contains(attributeSubscriptionId);
        val period  = attributeSubscription.invocation.options().gracePeriod();
        if (closed || !isAlone || !period.isPositive()) {
            removeAttributeSubscription(attributeSubscriptionId, effects);
        } else if (attributeSubscription.grace == null) {
            val running = new Running();
            attributeSubscription.grace      = running;
            attributeSubscription.graceTimer = nextNumber();
            effects.grace
                    .add(new GraceStart(attributeSubscriptionId, attributeSubscription.graceTimer, period, running));
        }
    }

    private void removeAttributeSubscription(long id, Effects effects) {
        detachSource(id, effects);
        val attributeSubscription = attributeSubscriptions.remove(id);
        if (attributeSubscription == null) {
            return;
        }
        release(attributeSubscription.grace, effects);
        val sharing = byInvocationKey.get(attributeSubscription.invocation);
        if (sharing != null && sharing.remove(id) && sharing.isEmpty()) {
            byInvocationKey.remove(attributeSubscription.invocation);
        }
    }

    /** Asks for a notification of every subscriber that depends on an attribute subscription and needs one. */
    private void requestNotifications(long attributeSubscriptionId, Effects effects) {
        val attributeSubscription = attributeSubscriptions.get(attributeSubscriptionId);
        if (attributeSubscription != null) {
            for (val subscriberId : List.copyOf(attributeSubscription.subscribers.keySet())) {
                requestNotification(subscriberId, effects);
            }
        }
    }

    /** Asks for the notifications of a subscriber if one is needed and nobody runs its notifications. */
    private void requestNotification(long id, Effects effects) {
        val subscriber = subscribers.get(id);
        if (subscriber != null && !subscriber.notifying && needsNotification(subscriber)
                && !effects.notify.contains(id)) {
            effects.notify.add(id);
        }
    }

    /**
     * Whether a subscriber needs a notification. First attribute bindings are
     * collected: an attribute dependency whose binding was never delivered leads
     * to a notification once every attribute dependency is bound. Updates are not
     * held back: a new binding of an attribute dependency whose binding was
     * delivered before leads to a notification at once.
     */
    private boolean needsNotification(SubscriberState subscriber) {
        boolean allDependenciesBound       = true;
        boolean hasUndeliveredFirstBinding = false;
        for (val invocation : subscriber.attributeDependencies) {
            val current = bindingOf(subscriber, invocation);
            if (current == null) {
                allDependenciesBound = false;
                continue;
            }
            val delivered = subscriber.deliveredBindings.get(invocation);
            if (delivered == null) {
                hasUndeliveredFirstBinding = true;
            } else if (delivered != current.sequence()) {
                // An undelivered update.
                return true;
            }
        }
        return allDependenciesBound && hasUndeliveredFirstBinding;
    }

    private @Nullable RepositorySource repositorySourceOf(KeySubscription subscription) {
        val attributeSubscription = attributeSubscriptions.get(subscription.attributeSubscriptionId());
        if (closed || attributeSubscription == null || attributeSubscription.generation != subscription.generation()
                || !(attributeSubscription.source instanceof RepositorySource repository)) {
            return null;
        }
        return repository;
    }

    private void apply(RepositoryUpdate update, Instant observedAt, Set<Long> changed) {
        val unavailable = update.unavailable();
        if (unavailable != null) {
            val status = new BindingStatus.Unavailable(unavailable);
            for (val sharing : byRepositoryKey.values()) {
                for (val id : sharing) {
                    bindFromRepository(id, status, observedAt, changed);
                }
            }
        } else {
            update.changed().forEach((key, status) -> {
                for (val id : byRepositoryKey.getOrDefault(key, Set.of())) {
                    bindFromRepository(id, status, observedAt, changed);
                }
            });
        }
        joinWhatIsApplied(changed);
    }

    /** Binds what the repository told for every subscribed key whose updates are all applied by now. */
    private void joinWhatIsApplied(Set<Long> changed) {
        for (val id : List.copyOf(joining)) {
            if (join(id, appliedUpdates)) {
                changed.add(id);
            }
            val attributeSubscription = attributeSubscriptions.get(id);
            if (attributeSubscription == null || !(attributeSubscription.source instanceof RepositorySource repository)
                    || repository.joined == null) {
                joining.remove(id);
            }
        }
    }

    /**
     * Binds what an update tells for a key. An update whose number is not greater
     * than the number the repository told when the key was subscribed does not
     * bind it: what the repository told then is newer.
     */
    private void bindFromRepository(long id, BindingStatus status, Instant observedAt, Set<Long> changed) {
        val attributeSubscription = attributeSubscriptions.get(id);
        if (attributeSubscription != null && attributeSubscription.source instanceof RepositorySource repository
                && (repository.joined == null || appliedUpdates > repository.joined.sequence())
                && bind(attributeSubscription, repository, status, appliedUpdates, observedAt)) {
            changed.add(id);
        }
    }

    /** Whether that is a new binding: a binding that did not change is none. */
    private static boolean bind(AttributeSubscriptionState attributeSubscription, RepositorySource repository,
            BindingStatus next, long update, Instant observedAt) {
        repository.sequence = update;
        if (next.equals(repository.status)) {
            return false;
        }
        repository.status = next;
        attributeSubscription.bind(next.value(), observedAt);
        return true;
    }

    /**
     * Takes over the binding the repository told when the key was subscribed,
     * once every update up to its number is applied. It carries the time it
     * arrived at the broker. An update that changed the key since then is newer
     * and stays.
     */
    private boolean join(long id, long applied) {
        val attributeSubscription = attributeSubscriptions.get(id);
        if (attributeSubscription == null || !(attributeSubscription.source instanceof RepositorySource repository)) {
            return false;
        }
        val subscribed = repository.joined;
        if (subscribed == null || subscribed.sequence() > applied) {
            return false;
        }
        repository.joined = null;
        if (repository.sequence > subscribed.sequence()) {
            return false;
        }
        return bind(attributeSubscription, repository, subscribed.status(), applied, repository.joinedAt);
    }

    /**
     * The key of an invocation: the invocation without its wish for a fresh
     * attribute subscription. Invocations with the same key share an attribute
     * subscription.
     */
    static AttributeFinderInvocation invocationKey(AttributeFinderInvocation invocation) {
        val options = invocation.options();
        if (!options.fresh()) {
            return invocation;
        }
        return new AttributeFinderInvocation(invocation.pdpId(), invocation.attributeName(), invocation.entity(),
                invocation.arguments(), new AttributeOptions(options.initialTimeOut(), options.pollInterval(),
                        options.backoff(), options.gracePeriod(), options.retries(), false),
                invocation.ctx());
    }
}
