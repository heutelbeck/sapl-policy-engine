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

import static io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint.notifyOnSubscribe;
import static io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint.notifyOnUnsubscribe;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

import io.sapl.api.pdp.IdentifiableAuthorizationSubscription;
import io.sapl.api.pdp.SubscriptionLifecycleListener;
import lombok.val;

/**
 * Announces the authorization subscriptions of one request to the subscription
 * lifecycle listeners. The listeners are those of the plugins of the PDP the
 * request follows. When the request follows a PDP with other plugins, the
 * listeners that are no longer among them see the end of the authorization
 * subscriptions and the listeners that joined see their begin. A listener that
 * stays sees nothing. Every listener therefore sees one begin and one end of
 * an authorization subscription, and a listener of replaced plugins is not
 * called again.
 */
final class SubscriptionLifecycleAnnouncement {

    private final ReentrantLock                               lock = new ReentrantLock();
    private final String                                      pdpId;
    private final List<IdentifiableAuthorizationSubscription> subscriptions;

    private List<SubscriptionLifecycleListener> listeners;
    private boolean                             ended;

    /**
     * @param pdpId the id of the PDP the request asks
     * @param subscriptions the authorization subscriptions of the request, each
     * with the id the listeners know it by
     * @param announced the listeners that have already seen the begin
     */
    SubscriptionLifecycleAnnouncement(String pdpId,
            List<IdentifiableAuthorizationSubscription> subscriptions,
            List<SubscriptionLifecycleListener> announced) {
        this.pdpId         = pdpId;
        this.subscriptions = subscriptions;
        this.listeners     = announced;
    }

    /**
     * Makes the given listeners the ones that know of the authorization
     * subscriptions. Does nothing after {@link #end()}.
     *
     * @param next the listeners of the plugins the request follows now
     */
    void follow(List<SubscriptionLifecycleListener> next) {
        lock.lock();
        try {
            if (ended || next == listeners) {
                return;
            }
            val left   = without(listeners, next);
            val joined = without(next, listeners);
            listeners = next;
            for (val subscription : subscriptions) {
                notifyOnUnsubscribe(left, subscription.subscriptionId());
            }
            for (val subscription : subscriptions) {
                notifyOnSubscribe(joined, subscription.subscriptionId(), subscription.subscription(), pdpId);
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Tells the listeners that the authorization subscriptions ended. Later
     * calls do nothing.
     */
    void end() {
        lock.lock();
        try {
            if (ended) {
                return;
            }
            ended = true;
            for (val subscription : subscriptions) {
                notifyOnUnsubscribe(listeners, subscription.subscriptionId());
            }
        } finally {
            lock.unlock();
        }
    }

    private static List<SubscriptionLifecycleListener> without(List<SubscriptionLifecycleListener> listeners,
            List<SubscriptionLifecycleListener> excluded) {
        if (excluded.isEmpty()) {
            return listeners;
        }
        val remaining = new ArrayList<SubscriptionLifecycleListener>(listeners.size());
        for (val listener : listeners) {
            if (!containsSame(excluded, listener)) {
                remaining.add(listener);
            }
        }
        return remaining;
    }

    private static boolean containsSame(List<SubscriptionLifecycleListener> listeners,
            SubscriptionLifecycleListener sought) {
        for (val listener : listeners) {
            if (listener == sought) {
                return true;
            }
        }
        return false;
    }

}
