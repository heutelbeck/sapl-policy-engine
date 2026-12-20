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
package io.sapl.pdp.remote;

import static java.util.List.copyOf;
import static java.util.List.of;
import static reactor.core.publisher.Flux.defer;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import lombok.val;
import reactor.core.publisher.Flux;

/** Correlates a single exchange. No member can grant access before the first round is complete. */
final class GroupResponses<T> {
    static final String ERROR_MEMBERSHIP = "The decision IDs do not match the requested group.";

    private final MultiAuthorizationSubscription group;
    private final Map<String, T>                 initial = new LinkedHashMap<>();
    private boolean                              complete;

    private GroupResponses(MultiAuthorizationSubscription group) {
        this.group = group;
    }

    static <T> Flux<T> verify(Object subscription, Flux<T> decisions) {
        if (subscription instanceof MultiAuthorizationSubscription group) {
            return defer(() -> decisions.concatMapIterable(new GroupResponses<T>(group)::accept, 1));
        }
        return decisions;
    }

    static <T> T checkBundle(Object subscription, T value) {
        if (subscription instanceof MultiAuthorizationSubscription group
                && value instanceof MultiAuthorizationDecision bundle) {
            if (group.size() != bundle.size()) {
                throw new IllegalArgumentException(ERROR_MEMBERSHIP);
            }
            for (val item : bundle) {
                if (group.getSubscription(item.subscriptionId()) == null) {
                    throw new IllegalArgumentException(ERROR_MEMBERSHIP);
                }
            }
        }
        return value;
    }

    private List<T> accept(T value) {
        if (!(value instanceof IdentifiableAuthorizationDecision(var id, var ignored))) {
            return of(checkBundle(group, value));
        }
        if (group.getSubscription(id) == null) {
            throw new IllegalArgumentException(ERROR_MEMBERSHIP);
        }
        if (complete) {
            return of(value);
        }
        val previous = initial.putIfAbsent(id, value);
        if (previous != null && !previous.equals(value)) {
            throw new IllegalArgumentException(ERROR_MEMBERSHIP);
        }
        if (initial.size() != group.size()) {
            return of();
        }
        complete = true;
        val first = copyOf(initial.values());
        initial.clear();
        return first;
    }
}
