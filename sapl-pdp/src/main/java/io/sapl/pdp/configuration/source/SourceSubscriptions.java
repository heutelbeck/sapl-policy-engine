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
package io.sapl.pdp.configuration.source;

import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import org.slf4j.Logger;

import io.sapl.pdp.configuration.source.PDPConfigurationSource.ConfigurationEvent;
import lombok.val;

/** Serializes registration and close without holding a lock during delivery or initial loading. */
final class SourceSubscriptions implements Iterable<Consumer<ConfigurationEvent>> {

    static final String WARN_SUBSCRIBER_THREW = "Configuration subscriber for PDP '{}' threw on {} and was isolated: {}";

    private final Set<Consumer<ConfigurationEvent>> listeners = ConcurrentHashMap.newKeySet();
    private boolean                                 activated;
    private volatile boolean                        closed;

    synchronized boolean registerAndClaimActivation(Consumer<ConfigurationEvent> listener) {
        if (closed) {
            return false;
        }
        listeners.add(listener);
        // A listener can close the source from its own hashCode or equals.
        if (closed) {
            listeners.clear();
            return false;
        }
        if (activated) {
            return false;
        }
        activated = true;
        return true;
    }

    void remove(Consumer<ConfigurationEvent> listener) {
        listeners.remove(listener);
    }

    synchronized boolean close() {
        if (closed) {
            return false;
        }
        closed = true;
        listeners.clear();
        return true;
    }

    boolean isClosed() {
        return closed;
    }

    static void warnSubscriberThrew(Logger logger, ConfigurationEvent event, Throwable failure) {
        val pdpId = switch (event) {
        case ConfigurationEvent.NewConfiguration(var configuration)       -> configuration.pdpId();
        case ConfigurationEvent.ConfigurationRemoved(var id)              -> id;
        case ConfigurationEvent.ConfigurationError(var id, var ignored)   -> id;
        case ConfigurationEvent.ConfigurationExpired(var id, var ignored) -> id;
        };
        logger.warn(WARN_SUBSCRIBER_THREW, pdpId, event.getClass().getSimpleName(), failure.getMessage());
    }

    @Override
    public Iterator<Consumer<ConfigurationEvent>> iterator() {
        return listeners.iterator();
    }
}
