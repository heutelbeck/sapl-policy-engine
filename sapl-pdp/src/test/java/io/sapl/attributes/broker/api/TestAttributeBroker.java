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
package io.sapl.attributes.broker.api;

import io.sapl.api.attributes.AttributeFinderInvocation;

import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.AttributeBindingsListener;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * In-memory {@link AttributeBroker} for tests, modelled on the production
 * PIP-based attribute lifecycle. Attribute
 * names are either registered (a PIP exists. The broker waits patiently for
 * values via {@link #publish}) or
 * unregistered (no PIP. An unbound invocation materialises immediately as
 * {@link Value#UNDEFINED}). This mirrors the eventual
 * production behaviour where the attribute repository falls back to UNDEFINED
 * when no PIP is registered.
 * <p>
 * Gate semantic: a subscription's gate stays closed until every declared
 * attribute dependency has a value in the mailbox.
 * PIP-registered invocations stay unbound until a publish lands. Unregistered invocations are
 * auto-filled with UNDEFINED at the
 * moment they enter a subscription's dep set. The first state where every dep
 * has a value opens the gate and notifies the
 * listener.
 * <p>
 * Another notification on dep growth: when a listener returns expanded attribute dependencies,
 * unregistered new invocations are auto-filled with
 * UNDEFINED. If the gate remains open after that step (or transitions to open),
 * the listener is notified once more so the
 * subscriber observes the new mailbox state. If the new attribute dependencies include
 * PIP-registered invocations that have no value yet, the gate
 * closes and no notification happens until a publish completes the set.
 * <p>
 * State mutations and reads on the broker and its subscriptions are guarded by
 * an intrinsic lock on the broker.
 * Listeners are notified outside the lock so they may freely close their subscription
 * or invoke other broker-touching
 * operations without re-entrance hazard.
 */
@Slf4j
public final class TestAttributeBroker implements AttributeBroker {

    private static final String ERROR_LISTENER_THREW                        = "The listener of subscription {} threw, which it must never do. This update is ignored: {}";
    private static final String ERROR_RETURNED_ATTRIBUTE_DEPENDENCIES_EMPTY = "The listener of subscription {} returned no attribute dependencies, which it must never do. This update is ignored and the current attribute dependencies are kept.";

    private static final Instant REFERENCE = Instant.parse("2025-01-01T00:00:00Z");

    private final Map<AttributeFinderInvocation, AttributeBinding> mailbox        = new HashMap<>();
    private final Map<String, SubscriptionImpl>                    subs           = new HashMap<>();
    private final Map<String, @Nullable Value>                     registeredPips = new HashMap<>();

    /**
     * Register a PIP for {@code attributeName} without a primed value. Subsequent
     * {@code open()} calls whose attribute dependency
     * set contains an invocation with this name will leave the invocation unbound (gate stays
     * closed for that invocation) until a publish
     * lands.
     */
    public synchronized void register(String attributeName) {
        registeredPips.put(attributeName, null);
    }

    /**
     * Register a PIP for {@code attributeName} with an initial value. Equivalent to
     * {@link #register(String)} followed
     * by an immediate publish to every invocation with this name that enters a
     * subscription's dep set. Tests that call this
     * before {@link #open(String, Set, AttributeBindingsListener)} see the gate open in one step
     * with the primed value already in the
     * attribute bindings.
     */
    public synchronized void register(String attributeName, Value initialValue) {
        registeredPips.put(attributeName, initialValue);
    }

    @Override
    public AttributeDependenciesSubscription open(String subscriptionId,
            Set<AttributeFinderInvocation> initialAttributeDependencies, AttributeBindingsListener listener) {
        if (subscriptionId == null || subscriptionId.isBlank()) {
            throw new IllegalArgumentException(ERROR_SUBSCRIPTION_ID_BLANK);
        }
        if (initialAttributeDependencies == null || initialAttributeDependencies.isEmpty()) {
            throw new IllegalArgumentException(ERROR_INITIAL_ATTRIBUTE_DEPENDENCIES_EMPTY);
        }
        SubscriptionImpl sub;
        boolean          notifyImmediately;
        synchronized (this) {
            if (subs.containsKey(subscriptionId)) {
                throw new IllegalArgumentException(ERROR_SUBSCRIPTION_ID_IN_USE.formatted(subscriptionId));
            }
            sub = new SubscriptionImpl(subscriptionId, new HashSet<>(initialAttributeDependencies), listener);
            subs.put(subscriptionId, sub);
            applyPipPolicyToAttributeDependencies(initialAttributeDependencies);
            notifyImmediately = sub.allAttributeDependenciesFulfilled();
            if (notifyImmediately) {
                sub.gateOpen = true;
            }
        }
        if (notifyImmediately) {
            sub.requestNotification();
        }
        return sub;
    }

    /**
     * For every invocation whose name is unregistered, auto-fill the mailbox with
     * {@link Value#UNDEFINED}. For every invocation whose
     * name is registered with a primed initial value, auto-fill the mailbox with
     * that value. Invocations whose name is
     * registered without a primed value are left untouched (patient: wait for
     * publish).
     *
     * @return {@code true} if any new entry was added to the mailbox
     */
    private boolean applyPipPolicyToAttributeDependencies(Set<AttributeFinderInvocation> invocations) {
        val     now         = REFERENCE;
        boolean mailboxGrew = false;
        for (val invocation : invocations) {
            if (mailbox.containsKey(invocation)) {
                continue;
            }
            val name = invocation.attributeName().full();
            if (registeredPips.containsKey(name)) {
                val initial = registeredPips.get(name);
                if (initial != null) {
                    mailbox.put(invocation, new AttributeBinding(initial, now));
                    mailboxGrew = true;
                }
            } else {
                mailbox.put(invocation, new AttributeBinding(Value.UNDEFINED, now));
                mailboxGrew = true;
            }
        }
        return mailboxGrew;
    }

    @Override
    public synchronized void close() {
        for (val sub : subs.values()) {
            sub.closed = true;
        }
        subs.clear();
        mailbox.clear();
        registeredPips.clear();
    }

    /**
     * Test hook: simulate a value arrival for a AttributeFinderInvocation. Updates the
     * mailbox (single slot, latest wins), opens
     * the gate for any subscription whose attribute dependencies are now all fulfilled, and notifies
     * the listeners outside the broker lock.
     */
    public void publish(AttributeFinderInvocation invocation, Value value) {
        List<SubscriptionImpl> toNotify;
        synchronized (this) {
            mailbox.put(invocation, new AttributeBinding(value, REFERENCE));
            toNotify = new ArrayList<>();
            for (val sub : subs.values()) {
                if (!sub.attributeDependencies.contains(invocation)) {
                    continue;
                }
                if (!sub.gateOpen && sub.allAttributeDependenciesFulfilled()) {
                    sub.gateOpen = true;
                    toNotify.add(sub);
                } else if (sub.gateOpen) {
                    toNotify.add(sub);
                }
            }
        }
        for (val sub : toNotify) {
            sub.requestNotification();
        }
    }

    /**
     * Test hook: publish a value to every currently subscribed invocation whose
     * {@code invocation.attributeName().full()} equals
     * {@code attributeName}.
     */
    public void publishByName(String attributeName, Value value) {
        Set<AttributeFinderInvocation> targets;
        synchronized (this) {
            targets = new HashSet<>();
            for (val sub : subs.values()) {
                for (val invocation : sub.attributeDependencies) {
                    if (invocation.attributeName().full().equals(attributeName)) {
                        targets.add(invocation);
                    }
                }
            }
        }
        for (val invocation : targets) {
            publish(invocation, value);
        }
    }

    /** Test introspection: ids of subscriptions currently open. */
    public synchronized Set<String> openSubscriptions() {
        return Set.copyOf(subs.keySet());
    }

    /**
     * Test introspection: every invocation currently subscribed across every open
     * subscription.
     */
    public synchronized Set<AttributeFinderInvocation> subscribedInvocations() {
        val all = new HashSet<AttributeFinderInvocation>();
        for (val sub : subs.values()) {
            all.addAll(sub.attributeDependencies);
        }
        return all;
    }

    private final class SubscriptionImpl implements AttributeDependenciesSubscription {
        final String                    id;
        final AttributeBindingsListener listener;
        Set<AttributeFinderInvocation>  attributeDependencies;
        boolean                         gateOpen;
        boolean                         closed;

        SubscriptionImpl(String id,
                Set<AttributeFinderInvocation> attributeDependencies,
                AttributeBindingsListener listener) {
            this.id                    = id;
            this.attributeDependencies = attributeDependencies;
            this.listener              = listener;
        }

        @Override
        public void close() {
            synchronized (TestAttributeBroker.this) {
                closed = true;
                subs.remove(id);
                gcOrphanedMailboxEntries();
            }
        }

        boolean allAttributeDependenciesFulfilled() {
            for (val invocation : attributeDependencies) {
                if (!mailbox.containsKey(invocation)) {
                    return false;
                }
            }
            return true;
        }

        Map<AttributeFinderInvocation, AttributeBinding> currentBindings() {
            val result = HashMap.<AttributeFinderInvocation, AttributeBinding>newHashMap(attributeDependencies.size());
            for (val invocation : attributeDependencies) {
                val v = mailbox.get(invocation);
                if (v != null) {
                    result.put(invocation, v);
                }
            }
            return Map.copyOf(result);
        }

        void requestNotification() {
            Map<AttributeFinderInvocation, AttributeBinding> bindings;
            AttributeBindingsListener                        currentListener;
            synchronized (TestAttributeBroker.this) {
                if (closed) {
                    return;
                }
                bindings        = currentBindings();
                currentListener = listener;
            }
            Set<AttributeFinderInvocation> newAttributeDependencies;
            try {
                newAttributeDependencies = currentListener.onAttributeBindings(bindings);
            } catch (RuntimeException e) {
                log.error(ERROR_LISTENER_THREW, id, e.getMessage(), e);
                return;
            }
            if (newAttributeDependencies == null || newAttributeDependencies.isEmpty()) {
                log.error(ERROR_RETURNED_ATTRIBUTE_DEPENDENCIES_EMPTY, id);
                return;
            }
            boolean notifyAgain;
            synchronized (TestAttributeBroker.this) {
                if (closed) {
                    return;
                }
                if (newAttributeDependencies.equals(attributeDependencies)) {
                    notifyAgain = false;
                } else {
                    val added = new HashSet<>(newAttributeDependencies);
                    added.removeAll(attributeDependencies);
                    attributeDependencies = new HashSet<>(newAttributeDependencies);
                    applyPipPolicyToAttributeDependencies(attributeDependencies);
                    val nowFulfilled    = allAttributeDependenciesFulfilled();
                    val addedHasMailbox = added.stream().anyMatch(mailbox::containsKey);
                    notifyAgain = addedHasMailbox && nowFulfilled;
                    gateOpen    = nowFulfilled;
                }
            }
            if (notifyAgain) {
                requestNotification();
            }
        }
    }

    private void gcOrphanedMailboxEntries() {
        val referenced = new HashSet<AttributeFinderInvocation>();
        for (val s : subs.values()) {
            referenced.addAll(s.attributeDependencies);
        }
        mailbox.keySet().retainAll(referenced);
    }
}
