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

import io.sapl.pdp.configuration.source.PDPConfigurationSource.ConfigurationEvent;

/** Serializes registration and close without holding a lock during delivery or initial loading. */
final class SourceSubscriptions implements Iterable<Consumer<ConfigurationEvent>> {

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

    @Override
    public Iterator<Consumer<ConfigurationEvent>> iterator() {
        return listeners.iterator();
    }
}
