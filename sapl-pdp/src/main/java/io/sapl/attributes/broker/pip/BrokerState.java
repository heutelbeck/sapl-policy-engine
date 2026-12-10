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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Absent;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import lombok.val;

import static io.sapl.attributes.broker.EvaluationLoop.guardingTheStack;
import static io.sapl.pdp.configuration.source.PdpIdValidator.requireValidPdpId;

/**
 * The state of the attribute broker: which attribute subscription serves which
 * invocation, what its source is, which subscriber depends on which attribute
 * subscription, and when a subscriber needs a notification.
 * <p>
 * The state is a state machine without a clock, a thread or a lock of its own.
 * Every method is one state transition of the broker: it takes what happened,
 * changes the state, and returns the {@link Effects} the broker carries out. The
 * broker hands over the subscriptions at the attribute repository at the end of
 * the state transition, still under the lock that guards the state, and carries
 * out everything else after it has released the lock. So no code of a PIP or of
 * a subscriber ever runs inside a state transition, and nobody waits inside one.
 * <p>
 * Whether something that comes back from outside still applies is decided by one
 * number: the generation of an attribute subscription counts its sources. What a
 * source of an earlier generation reports is ignored.
 */
final class BrokerState {

    static final String ERROR_BROKER_CLOSED    = "Cannot open a subscription: the attribute broker is closed.";
    static final String ERROR_DEPENDENCY_CYCLE = "Cyclic attribute dependency detected: the attribute depends on its own value.";
    static final String ERROR_NOT_COMPARABLE   = "The entity or an argument of the attribute is nested too deeply to be compared with those of another attribute.";

    private final @Nullable String                                                            defaultRepositoryName;
    private final Function<AttributeFinderInvocation, @Nullable AttributeFinderSpecification> resolve;

    private final Map<Long, AttributeSubscriptionState>      attributeSubscriptions = new HashMap<>();
    private final Map<AttributeFinderInvocation, List<Long>> byInvocationKey        = new HashMap<>();
    private final Map<Long, SubscriberState>                 subscribers            = new LinkedHashMap<>();
    // What the broker holds of the repository, per attribute repository instance, PDP id and
    // subscribed address. An address names neither, so the same address under two PDP ids or in
    // two instances is held twice.
    private final Map<PdpIdInInstance, Map<AttributeAddress, SubscribedAddress>> subscribedAddresses = new HashMap<>();
    // Counts everything that needs a number of its own.
    private long    numbered;
    private boolean closed;

    /**
     * @param defaultRepositoryName the name of the attribute repository instance
     * that serves an invocation no PIP serves and that names no instance, or
     * {@code null} if no attribute repository instance serves any invocation
     * @param resolve the attribute finder that serves an invocation according to
     * the catalog of loaded PIPs, or {@code null} if none does
     */
    BrokerState(@Nullable String defaultRepositoryName,
            Function<AttributeFinderInvocation, @Nullable AttributeFinderSpecification> resolve) {
        this.defaultRepositoryName = defaultRepositoryName;
        this.resolve               = resolve;
    }

    /**
     * What the broker carries out after a state transition: the subscriptions at
     * the repository still under the lock, everything else outside of it.
     */
    static final class Effects {
        // What the state transition let go of. It is closed first.
        final List<AutoCloseable> released = new ArrayList<>();
        // The PIP sources to connect and follow from now on.
        final List<SourceStart> start = new ArrayList<>();
        // The grace periods to wait for.
        final List<GraceStart> grace = new ArrayList<>();
        // The addresses whose subscription at the repository is taken back, per PDP id in an instance. Taken
        // back first.
        final Map<PdpIdInInstance, Set<AttributeAddress>> unsubscribe = new HashMap<>();
        // The addresses to subscribe at the repository, per PDP id in an instance, each in one subscription.
        final Map<PdpIdInInstance, Set<AttributeAddress>> subscribe = new HashMap<>();
        // The number of that subscription, to tell its answer from the answer to another one.
        long subscription;
        // The subscribers a notification is needed for.
        final List<Long> notify = new ArrayList<>();
        // The attribute dependencies that hold an error value, since comparing them overflowed the stack. Logged.
        final List<NotComparable> notComparable = new ArrayList<>();

        /** Whether there is something to carry out outside the lock. */
        boolean isEmptyOutsideTheLock() {
            return released.isEmpty() && start.isEmpty() && grace.isEmpty() && notify.isEmpty()
                    && notComparable.isEmpty();
        }
    }

    /**
     * An attribute dependency whose entity or arguments could not be compared
     * with those of another one, since comparing them overflowed the stack. It
     * names attributes, never the value, which is too large to log.
     *
     * @param attribute the name of the attribute of the attribute dependency
     * @param producedBy the name of the attribute whose binding is the entity or
     * an argument, or {@code null} if none of the subscriber is
     */
    record NotComparable(String attribute, @Nullable String producedBy) {}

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
     * within a state transition, the broker attaches what runs, and releasing the handle stops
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

    private record SequencedBinding(AttributeBinding binding, long sequence) {}

    /** What feeds an attribute subscription. */
    private sealed interface Source {
        record Pip(AttributeFinderSpecification specification) implements Source {}

        record Nothing() implements Source {}

        // A source that could not be connected. Whatever the catalog names takes its place.
        record Failed() implements Source {}

        // The address holds in the PDP id of the invocation of the attribute subscription.
        record Repository(AttributeAddress address) implements Source {}
    }

    /**
     * A PDP id in an attribute repository instance: where the addresses of an
     * invocation hold.
     *
     * @param attributeRepository the name of the attribute repository
     * instance
     * @param pdpId the PDP id
     */
    record PdpIdInInstance(String attributeRepository, String pdpId) {}

    /**
     * An address the broker has subscribed at the repository once, for every
     * attribute subscription the repository serves through it.
     */
    private static final class SubscribedAddress {
        private final Set<Long> attributeSubscriptions = new HashSet<>();
        // The number of the subscription at the repository whose answer counts.
        private final long subscription;
        // The value a policy sees, once the repository answered. Null until then.
        @Nullable
        private Value value;

        SubscribedAddress(long subscription) {
            this.subscription = subscription;
        }
    }

    private static final Source NOTHING = new Source.Nothing();
    private static final Source FAILED  = new Source.Failed();

    private static final class AttributeSubscriptionState {
        private final AttributeFinderInvocation invocation;
        private Source                          source = NOTHING;
        // Counts the sources that have fed this attribute subscription.
        private long             generation;
        @Nullable
        private SequencedBinding binding;
        private long             bindingSequences;
        // How many attribute dependencies of each subscriber this serves.
        private final Map<Long, Integer> subscribers = new LinkedHashMap<>();
        // Holds an error of its own, of a dependency cycle or of an invocation that cannot be compared. It never
        // gets a source and is shared with nobody, so it is not listed under its invocation key.
        private boolean holdsItsOwnError;
        // What follows the PIP source.
        @Nullable
        private Running running;
        // The grace period that runs since the last subscriber left, by its number.
        private long    graceTimer;
        @Nullable
        private Running grace;

        AttributeSubscriptionState(AttributeFinderInvocation invocation) {
            this.invocation = invocation;
        }

        void bind(Value value, Instant timestamp) {
            bindingSequences++;
            binding = new SequencedBinding(new AttributeBinding(value, timestamp), bindingSequences);
        }
    }

    private static final class SubscriberState {
        private final String                    name;
        private final AttributeBindingsListener listener;
        // The attribute subscription whose source opened this subscriber, or null.
        private final @Nullable Long origin;
        // The generation of the source that opened this subscriber. A later source of the origin did not.
        private final long                                 originGeneration;
        private Set<AttributeFinderInvocation>             attributeDependencies  = Set.of();
        private final Map<AttributeFinderInvocation, Long> attributeSubscriptions = new HashMap<>();
        // The binding of each invocation a notification of this subscriber has captured.
        private final Map<AttributeFinderInvocation, Long> deliveredBindings = new HashMap<>();
        // The notifications of this subscriber are claimed: someone runs them until none is needed.
        private boolean notifying;

        SubscriberState(String name, AttributeBindingsListener listener, @Nullable Long origin, long originGeneration) {
            this.name             = name;
            this.listener         = listener;
            this.origin           = origin;
            this.originGeneration = originGeneration;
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
        val subscriber = new SubscriberState(name, listener, origin, generationOf(origin));
        subscribers.put(id, subscriber);
        applyAttributeDependencies(id, subscriber, attributeDependencies, now, effects);
        requestNotification(id, effects);
        return new Opened(id, effects);
    }

    private long generationOf(@Nullable Long attributeSubscriptionId) {
        if (attributeSubscriptionId == null) {
            return 0;
        }
        val attributeSubscription = attributeSubscriptions.get(attributeSubscriptionId);
        return attributeSubscription == null ? 0 : attributeSubscription.generation;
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
     * Hands out the listener of a subscriber and the attribute bindings of the
     * notification that is needed, to the one who holds the claim on its
     * notifications. The claim is given with the request for a notification, and
     * its holder runs every further notification until none is needed, which
     * ends the claim. Bindings that arrive meanwhile ask for no further
     * notification: the holder captures every binding that is in place by then.
     *
     * @return the notification, or {@code null} if none is needed any more
     */
    @Nullable
    Notification startNotification(long id) {
        val subscriber = subscribers.get(id);
        if (subscriber == null) {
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
                && !isTheSame(wanted, subscriber.attributeDependencies)) {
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
     * as an error value, until the next change of the catalog attaches what the
     * catalog names then: an attribute finder, or the repository.
     */
    Effects sourceFailed(long attributeSubscriptionId, long generation, Value failure, Instant now) {
        val effects               = new Effects();
        val attributeSubscription = attributeSubscriptions.get(attributeSubscriptionId);
        if (attributeSubscription == null || attributeSubscription.generation != generation) {
            return effects;
        }
        detachSource(attributeSubscriptionId, effects);
        attributeSubscription.generation++;
        attributeSubscription.source = FAILED;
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
     * After a change of the catalog, every attribute dependency whose attribute
     * subscription is no longer served by what the catalog names is taken up as
     * if it were new: an invocation that asks for a fresh attribute subscription
     * gets one of its own when a PIP serves it, every other one shares one with
     * the same key. A new attribute subscription keeps the binding of the one it
     * replaces until its source delivers. The attribute subscriptions that were
     * replaced are released, also those in their grace period.
     */
    Effects catalogChanged(Instant now) {
        val effects  = new Effects();
        val replaced = new ArrayList<Long>();
        attributeSubscriptions.forEach((id, attributeSubscription) -> {
            if (!attributeSubscription.holdsItsOwnError
                    && !isServedBy(attributeSubscription.source, resolve.apply(attributeSubscription.invocation))) {
                replaced.add(id);
            }
        });
        // An attribute subscription that is replaced is shared by no invocation that is taken up again.
        for (val id : replaced) {
            val key     = attributeSubscriptions.get(id).invocation;
            val sharing = byInvocationKey.get(key);
            if (sharing != null && sharing.remove(id) && sharing.isEmpty()) {
                byInvocationKey.remove(key);
            }
        }
        val moved = new LinkedHashSet<Long>();
        for (val id : replaced) {
            val attributeSubscription = attributeSubscriptions.get(id);
            for (val subscriberId : List.copyOf(attributeSubscription.subscribers.keySet())) {
                takeUpAgain(subscriberId, id, attributeSubscription.binding, now, effects);
                moved.add(subscriberId);
            }
            removeAttributeSubscription(id, effects);
        }
        moved.forEach(subscriberId -> requestNotification(subscriberId, effects));
        return effects;
    }

    /**
     * Takes up the attribute dependencies a subscriber has on a replaced
     * attribute subscription as if they were new, those that ask for a fresh one
     * first, as when they are applied. A dependency that comes to share another
     * attribute subscription counts as never delivered, so that the subscriber
     * gets the binding it finds there.
     */
    private void takeUpAgain(long subscriberId, long replacedId, @Nullable SequencedBinding binding, Instant now,
            Effects effects) {
        val subscriber = subscribers.get(subscriberId);
        for (val fresh : List.of(true, false)) {
            for (val invocation : List.copyOf(subscriber.attributeSubscriptions.keySet())) {
                if (invocation.options().fresh() == fresh
                        && subscriber.attributeSubscriptions.get(invocation) == replacedId) {
                    val id = attributeSubscriptionFor(subscriber, invocation, binding, now, effects);
                    attributeSubscriptions.get(id).subscribers.merge(subscriberId, 1, Integer::sum);
                    subscriber.attributeSubscriptions.put(invocation, id);
                    if (attributeSubscriptions.get(id).binding != binding) {
                        subscriber.deliveredBindings.remove(invocation);
                    }
                }
            }
        }
    }

    /**
     * Whether a source is the one the catalog names: the attribute finder, otherwise the repository if there is one.
     */
    private boolean isServedBy(Source source, @Nullable AttributeFinderSpecification desired) {
        if (desired != null) {
            return source instanceof Source.Pip(var specification) && specification == desired;
        }
        if (defaultRepositoryName != null) {
            return source instanceof Source.Repository;
        }
        return source instanceof Source.Nothing;
    }

    /**
     * Takes over the answer of the repository to a subscription under a PDP
     * id in an instance: the attribute value at every address it subscribed, all from one
     * moment. An address whose subscription was taken back since, or that a
     * later subscription subscribes again, is left out: that answer is not the
     * one that counts.
     */
    Effects repositoryAnswered(long subscription, PdpIdInInstance pdpIdInInstance,
            Map<AttributeAddress, AttributeValue> answer, Instant now) {
        val changed = new HashSet<Long>();
        val ofPdpId = subscribedAddresses.getOrDefault(pdpIdInInstance, Map.of());
        answer.forEach((address, value) -> {
            val subscribed = ofPdpId.get(address);
            if (subscribed != null && subscribed.subscription == subscription && subscribed.value == null) {
                bindAddress(subscribed, valueForPolicy(value), now, changed);
            }
        });
        return notificationsFor(changed);
    }

    /**
     * Takes over a change the repository tells for a PDP id in an instance: the new attribute
     * values of one transaction or of the end of a time to live. All bindings
     * of the change are in place before a notification can capture any of them.
     * An address whose answer has not arrived yet is left out: its answer comes
     * later and is newer.
     */
    Effects repositoryChanged(PdpIdInInstance pdpIdInInstance, Map<AttributeAddress, AttributeValue> changes,
            Instant now) {
        val changed = new HashSet<Long>();
        val ofPdpId = subscribedAddresses.getOrDefault(pdpIdInInstance, Map.of());
        changes.forEach((address, value) -> {
            val subscribed = ofPdpId.get(address);
            if (subscribed != null && subscribed.value != null) {
                bindAddress(subscribed, valueForPolicy(value), now, changed);
            }
        });
        return notificationsFor(changed);
    }

    /** Closes the broker: every subscriber and every attribute subscription is let go of. */
    Effects close() {
        val effects = new Effects();
        closed = true;
        subscribers.clear();
        byInvocationKey.clear();
        for (val attributeSubscription : attributeSubscriptions.values()) {
            release(attributeSubscription.running, effects);
            release(attributeSubscription.grace, effects);
        }
        attributeSubscriptions.clear();
        subscribedAddresses.forEach((pdpIdInInstance, ofPdpId) -> effects.unsubscribe.put(pdpIdInInstance,
                new HashSet<>(ofPdpId.keySet())));
        subscribedAddresses.clear();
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
        val leftOut = new ArrayList<AttributeFinderInvocation>();
        for (val fresh : List.of(true, false)) {
            for (val invocation : wanted) {
                if (invocation.options().fresh() == fresh && !takeUp(id, subscriber, invocation, now, effects)) {
                    leftOut.add(invocation);
                }
            }
        }
        for (val invocation : List.copyOf(subscriber.attributeSubscriptions.keySet())) {
            if (!isWanted(wanted, invocation)) {
                subscriber.deliveredBindings.remove(invocation);
                detach(subscriber.attributeSubscriptions.remove(invocation), id, effects);
            }
        }
        subscriber.attributeDependencies = leftOut.isEmpty() ? Set.copyOf(wanted) : without(wanted, leftOut);
    }

    /**
     * Lets an attribute subscription serve an attribute dependency of a
     * subscriber, unless one does already. Every comparison of the invocation
     * with those the broker holds comes before the state changes, so that an
     * overflow of the stack while comparing changes nothing. Then the attribute
     * dependency gets an attribute subscription of its own that holds an error
     * value.
     *
     * @return false if the attribute dependency cannot even be held, since it
     * cannot be compared with one the subscriber has
     */
    private boolean takeUp(long id, SubscriberState subscriber, AttributeFinderInvocation invocation, Instant now,
            Effects effects) {
        try {
            guardingTheStack(() -> subscriber.attributeSubscriptions.computeIfAbsent(invocation, absent -> {
                val attributeSubscriptionId = attributeSubscriptionFor(subscriber, invocation, now, effects);
                attributeSubscriptions.get(attributeSubscriptionId).subscribers.merge(id, 1, Integer::sum);
                return attributeSubscriptionId;
            }));
            return true;
        } catch (IllegalStateException overflow) {
            return takeUpNotComparable(id, subscriber, invocation, now, effects);
        }
    }

    /**
     * Lets an attribute subscription of its own that holds an error value serve
     * an attribute dependency that cannot be compared with those the broker
     * holds. An attribute dependency of the subscriber that cannot be told apart
     * from it is let go of first, as the one it replaces, so that comparing the
     * subscriber's own attribute dependencies cannot overflow the stack again.
     *
     * @return false if the attribute dependency cannot even be held
     */
    private boolean takeUpNotComparable(long id, SubscriberState subscriber, AttributeFinderInvocation invocation,
            Instant now, Effects effects) {
        effects.notComparable
                .add(new NotComparable(invocation.attributeName().full(), producerOf(subscriber, invocation)));
        letGoOfIndistinguishable(id, subscriber, invocation, effects);
        val attributeSubscriptionId = attributeSubscriptionOfItsOwn(invocation, Value.error(ERROR_NOT_COMPARABLE), now);
        try {
            guardingTheStack(() -> subscriber.attributeSubscriptions.put(invocation, attributeSubscriptionId));
        } catch (IllegalStateException overflow) {
            attributeSubscriptions.remove(attributeSubscriptionId);
            return false;
        }
        attributeSubscriptions.get(attributeSubscriptionId).subscribers.merge(id, 1, Integer::sum);
        return true;
    }

    /**
     * Lets go of every attribute dependency of a subscriber whose comparison
     * with the invocation overflows the stack. Only an invocation with the same
     * hash is ever compared with it.
     */
    private void letGoOfIndistinguishable(long id, SubscriberState subscriber, AttributeFinderInvocation invocation,
            Effects effects) {
        val hash    = invocation.hashCode();
        val held    = new ArrayList<>(subscriber.attributeSubscriptions.entrySet());
        val letGoOf = new ArrayList<Map.Entry<AttributeFinderInvocation, Long>>();
        for (val entry : held) {
            val other = entry.getKey();
            if (other != invocation && other.hashCode() == hash && !isComparable(other, invocation)) {
                letGoOf.add(entry);
            }
        }
        if (letGoOf.isEmpty()) {
            return;
        }
        subscriber.attributeSubscriptions.clear();
        for (val entry : held) {
            if (letGoOf.stream().noneMatch(gone -> gone.getKey() == entry.getKey())) {
                subscriber.attributeSubscriptions.put(entry.getKey(), entry.getValue());
            }
        }
        val delivered = new ArrayList<>(subscriber.deliveredBindings.entrySet());
        subscriber.deliveredBindings.clear();
        for (val entry : delivered) {
            if (letGoOf.stream().noneMatch(gone -> gone.getKey() == entry.getKey())) {
                subscriber.deliveredBindings.put(entry.getKey(), entry.getValue());
            }
        }
        letGoOf.forEach(gone -> detach(gone.getValue(), id, effects));
    }

    /**
     * The name of the attribute whose binding, as the subscriber has it, is the
     * very entity or an argument of the invocation, so that the log can name
     * where a value that cannot be compared comes from.
     */
    private @Nullable String producerOf(SubscriberState subscriber, AttributeFinderInvocation invocation) {
        for (val dependency : subscriber.attributeDependencies) {
            val current = bindingOf(subscriber, dependency);
            if (current != null) {
                val value = current.binding().value();
                if (value == invocation.entity()
                        || invocation.arguments().stream().anyMatch(argument -> argument == value)) {
                    return dependency.attributeName().full();
                }
            }
        }
        return null;
    }

    /** Whether comparing two invocations returns, whatever it returns. */
    private static boolean isComparable(AttributeFinderInvocation one, AttributeFinderInvocation other) {
        try {
            guardingTheStack(() -> one.equals(other));
            return true;
        } catch (IllegalStateException overflow) {
            return false;
        }
    }

    /**
     * Whether the attribute dependencies a listener wants are those the
     * subscriber has. Two sets that cannot be compared count as different, so
     * that they are taken up one by one.
     */
    private static boolean isTheSame(Set<AttributeFinderInvocation> wanted, Set<AttributeFinderInvocation> current) {
        try {
            return guardingTheStack(() -> wanted.equals(current));
        } catch (IllegalStateException overflow) {
            return false;
        }
    }

    /**
     * Whether a listener still wants an attribute dependency. One that cannot be
     * compared with those it wants is not wanted: the one it cannot be told
     * apart from replaces it.
     */
    private static boolean isWanted(Set<AttributeFinderInvocation> wanted, AttributeFinderInvocation invocation) {
        try {
            return guardingTheStack(() -> wanted.contains(invocation));
        } catch (IllegalStateException overflow) {
            return false;
        }
    }

    /** The wanted attribute dependencies without those left out, told apart by identity. */
    private static Set<AttributeFinderInvocation> without(Set<AttributeFinderInvocation> wanted,
            List<AttributeFinderInvocation> leftOut) {
        val kept = new ArrayList<AttributeFinderInvocation>();
        for (val invocation : wanted) {
            if (leftOut.stream().noneMatch(left -> left == invocation)) {
                kept.add(invocation);
            }
        }
        return Set.copyOf(kept);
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
        return attributeSubscriptionFor(subscriber, invocation, null, now, effects);
    }

    /**
     * The attribute subscription that serves an invocation, as above. A new one
     * starts with the given binding, which a source that is replaced leaves.
     */
    private long attributeSubscriptionFor(SubscriberState subscriber, AttributeFinderInvocation invocation,
            @Nullable SequencedBinding binding, Instant now, Effects effects) {
        val key = invocationKey(invocation);
        if (closesADependencyCycle(subscriber, key)) {
            return attributeSubscriptionOfItsOwn(key, Value.error(ERROR_DEPENDENCY_CYCLE), now);
        }
        val desired = resolve.apply(key);
        // The last comparison of the key with those of other invocations. The state has not changed before it.
        val shared  = byInvocationKey.computeIfAbsent(key, absent -> new ArrayList<>());
        val isFresh = invocation.options().fresh() && desired != null;
        if (!isFresh && !shared.isEmpty()) {
            val id                    = sharedBy(subscriber, shared);
            val attributeSubscription = attributeSubscriptions.get(id);
            release(attributeSubscription.grace, effects);
            attributeSubscription.grace = null;
            return id;
        }
        val id                    = nextNumber();
        val attributeSubscription = new AttributeSubscriptionState(key);
        if (binding != null) {
            attributeSubscription.binding          = binding;
            attributeSubscription.bindingSequences = binding.sequence();
        }
        attributeSubscriptions.put(id, attributeSubscription);
        shared.add(id);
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
     * attribute subscription nor other options hide a dependency cycle. A
     * subscriber a replaced source opened feeds nothing any more.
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
                if (dependentSubscriber != null && dependentSubscriber.origin != null
                        && dependentSubscriber.originGeneration == generationOf(dependentSubscriber.origin)) {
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

    /**
     * An attribute subscription of its own, without a source, that holds an
     * error: of a dependency cycle, or of an invocation that cannot be compared.
     */
    private long attributeSubscriptionOfItsOwn(AttributeFinderInvocation invocation, Value error, Instant now) {
        val id                    = nextNumber();
        val attributeSubscription = new AttributeSubscriptionState(invocation);
        attributeSubscription.holdsItsOwnError = true;
        attributeSubscription.bind(error, now);
        attributeSubscriptions.put(id, attributeSubscription);
        // It is shared with nobody, so it is not listed under its invocation key.
        return id;
    }

    /**
     * Lets what the catalog names feed an attribute subscription. The binding it
     * has stays until a PIP delivers. The absence of every source binds at once,
     * the repository once it has answered for the address. An address is
     * subscribed at the repository only by the first attribute subscription that
     * needs it.
     */
    private void attachSource(long id, @Nullable AttributeFinderSpecification desired, Instant now, Effects effects) {
        val attributeSubscription = attributeSubscriptions.get(id);
        attributeSubscription.generation++;
        if (desired != null) {
            val running = new Running();
            // The binding stems from the source before this one and is kept until this one delivers.
            val retained = attributeSubscription.binding != null;
            attributeSubscription.source  = new Source.Pip(desired);
            attributeSubscription.running = running;
            effects.start.add(new SourceStart(id, attributeSubscription.generation, desired,
                    attributeSubscription.invocation, retained, running));
        } else if (defaultRepositoryName != null) {
            attachRepository(id, attributeSubscription, now, effects);
        } else {
            attributeSubscription.source = NOTHING;
            attributeSubscription.bind(Value.UNDEFINED, now);
        }
    }

    /**
     * Lets the repository feed an attribute subscription. An invocation the
     * repository has no address for is left without a source and holds the
     * refusal as an error value, as a source that could not be connected does.
     */
    private void attachRepository(long id, AttributeSubscriptionState attributeSubscription, Instant now,
            Effects effects) {
        final String           pdpId;
        final AttributeAddress address;
        try {
            pdpId   = requireValidPdpId(attributeSubscription.invocation.pdpId());
            address = AttributeAddress.fromInvocation(attributeSubscription.invocation);
        } catch (IllegalArgumentException refusal) {
            attributeSubscription.source = FAILED;
            attributeSubscription.bind(Value.error(refusal.getMessage()), now);
            return;
        }
        attributeSubscription.source = new Source.Repository(address);
        val pdpIdInInstance = new PdpIdInInstance(attributeRepositoryOf(attributeSubscription.invocation), pdpId);
        val subscribed      = subscribedAddresses.computeIfAbsent(pdpIdInInstance, absent -> new HashMap<>())
                .computeIfAbsent(address, absent -> subscribe(pdpIdInInstance, absent, effects));
        subscribed.attributeSubscriptions.add(id);
        if (subscribed.value != null) {
            attributeSubscription.bind(subscribed.value, now);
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
        if (attributeSubscription.source instanceof Source.Repository(var address)) {
            val pdpIdInInstance = pdpIdInInstanceOf(attributeSubscription.invocation);
            val ofPdpId         = subscribedAddresses.getOrDefault(pdpIdInInstance, Map.of());
            val subscribed      = ofPdpId.get(address);
            if (subscribed != null && subscribed.attributeSubscriptions.remove(id)
                    && subscribed.attributeSubscriptions.isEmpty()) {
                ofPdpId.remove(address);
                if (ofPdpId.isEmpty()) {
                    subscribedAddresses.remove(pdpIdInInstance);
                }
                // Subscribed and let go of within this state transition, the repository need not see it.
                val toSubscribe = effects.subscribe.get(pdpIdInInstance);
                if (toSubscribe == null || !toSubscribe.remove(address)) {
                    effects.unsubscribe.computeIfAbsent(pdpIdInInstance, absent -> new HashSet<>()).add(address);
                }
            }
        }
    }

    /** Adds an address to the one subscription at the repository of this state transition. */
    private SubscribedAddress subscribe(PdpIdInInstance pdpIdInInstance, AttributeAddress address, Effects effects) {
        if (effects.subscription == 0) {
            effects.subscription = nextNumber();
        }
        effects.subscribe.computeIfAbsent(pdpIdInInstance, absent -> new HashSet<>()).add(address);
        return new SubscribedAddress(effects.subscription);
    }

    private PdpIdInInstance pdpIdInInstanceOf(AttributeFinderInvocation invocation) {
        return new PdpIdInInstance(attributeRepositoryOf(invocation), invocation.pdpId());
    }

    /**
     * The name of the attribute repository instance an invocation reads: the
     * one it names, otherwise the default instance.
     */
    private String attributeRepositoryOf(AttributeFinderInvocation invocation) {
        val named = invocation.attributeRepository();
        return named == null ? defaultRepositoryName : named;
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
        if (attributeSubscription.holdsItsOwnError) {
            removeAttributeSubscription(attributeSubscriptionId, effects);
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
        if (attributeSubscription.holdsItsOwnError) {
            return;
        }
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

    /**
     * Asks for the notifications of a subscriber if one is needed and nobody runs
     * its notifications. The request carries the claim on them, so that the
     * subscriber gets one runner, however many transitions ask for it.
     */
    private void requestNotification(long id, Effects effects) {
        val subscriber = subscribers.get(id);
        if (subscriber != null && !subscriber.notifying && needsNotification(subscriber)) {
            subscriber.notifying = true;
            effects.notify.add(id);
        }
    }

    /**
     * Whether a subscriber needs a notification. First attribute bindings are
     * collected: an attribute dependency whose binding was never delivered leads
     * to a notification once every attribute dependency is bound. Updates are not
     * held back: a new binding of an attribute dependency whose binding was
     * delivered before leads to a notification at once. A subscriber with a
     * binding that waits for the answer of the repository gets no notification
     * until the answer is in place: that binding stems from before, and a change
     * that arrived in the meantime may have bound other attribute dependencies
     * to newer values of the same transaction.
     */
    private boolean needsNotification(SubscriberState subscriber) {
        if (holdsABindingThatAwaitsTheRepository(subscriber)) {
            return false;
        }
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

    /**
     * Whether an attribute dependency of a subscriber has a binding while the
     * repository serves it through an address it has not answered yet.
     */
    private boolean holdsABindingThatAwaitsTheRepository(SubscriberState subscriber) {
        for (val id : subscriber.attributeSubscriptions.values()) {
            val attributeSubscription = attributeSubscriptions.get(id);
            if (attributeSubscription != null && attributeSubscription.binding != null
                    && attributeSubscription.source instanceof Source.Repository(var address)) {
                val subscribed = subscribedAddresses
                        .getOrDefault(pdpIdInInstanceOf(attributeSubscription.invocation), Map.of()).get(address);
                if (subscribed != null && subscribed.value == null) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Binds a new value to every attribute subscription the repository serves
     * through an address. A value a policy sees as unchanged is no new binding,
     * so an absent value and an explicit UNDEFINED do not lead to a notification.
     */
    private void bindAddress(SubscribedAddress subscribed, Value value, Instant now, Set<Long> changed) {
        if (value.equals(subscribed.value)) {
            return;
        }
        subscribed.value = value;
        for (val id : subscribed.attributeSubscriptions) {
            attributeSubscriptions.get(id).bind(value, now);
            changed.add(id);
        }
    }

    private Effects notificationsFor(Set<Long> changedAttributeSubscriptions) {
        val effects = new Effects();
        for (val id : changedAttributeSubscriptions) {
            requestNotifications(id, effects);
        }
        return effects;
    }

    /** The value a policy sees for an attribute value of the repository. */
    static Value valueForPolicy(AttributeValue attributeValue) {
        return switch (attributeValue) {
        case Present(var value)      -> value;
        case Absent ignored          -> Value.UNDEFINED;
        case Unavailable(var reason) -> reason;
        };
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
                invocation.arguments(),
                new AttributeOptions(options.initialTimeOut(), options.pollInterval(), options.backoff(),
                        options.gracePeriod(), options.retries(), false),
                invocation.ctx(), invocation.attributeRepository());
    }
}
