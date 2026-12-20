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

import static reactor.core.publisher.Sinks.empty;

import java.util.concurrent.atomic.AtomicBoolean;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * Cancels active exchanges and retry delays together. A publisher obtained
 * before close can also be subscribed to afterwards.
 */
final class RemotePdpLifecycle {

    private final AtomicBoolean     closed   = new AtomicBoolean();
    private final Sinks.Empty<Void> shutdown = empty();

    <T> Flux<T> untilClosed(Flux<T> stream) {
        return Flux.defer(() -> closed.get() ? Flux.empty() : stream.takeUntilOther(shutdown.asMono()));
    }

    <T> Mono<T> untilClosed(Mono<T> request) {
        return Mono.defer(() -> closed.get() ? Mono.empty() : request.takeUntilOther(shutdown.asMono()));
    }

    boolean isClosed() {
        return closed.get();
    }

    void close() {
        if (closed.compareAndSet(false, true)) {
            shutdown.tryEmitEmpty();
        }
    }
}
