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

import io.sapl.api.model.Poll;
import io.sapl.api.stream.Stream;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Marks a thread while it runs code of a PIP, and tells which attribute
 * subscription that code feeds. So a broker that is called from within that code
 * knows where the call comes from.
 */
@UtilityClass
class AttributeSourceCall {

    /**
     * Where a call into a PIP comes from.
     *
     * @param broker the broker that made the call, or {@code null} if it is not
     * known
     * @param attributeSubscriptionId the attribute subscription the call feeds
     */
    record Origin(@Nullable Object broker, long attributeSubscriptionId) {}

    private static final Origin              UNKNOWN   = new Origin(null, 0);
    private static final ThreadLocal<Origin> IN_SOURCE = new ThreadLocal<>();

    static boolean active() {
        return IN_SOURCE.get() != null;
    }

    /** The origin of the PIP code this thread runs, or {@code null} if it runs none. */
    static @Nullable Origin origin() {
        return IN_SOURCE.get();
    }

    /** Runs code of a PIP. The origin of an enclosing call stays in place. */
    static <T> T invoke(Supplier<T> operation) {
        val prior = IN_SOURCE.get();
        return invoke(prior == null ? UNKNOWN : prior, operation);
    }

    /** Runs code of a PIP that feeds the attribute subscription of {@code origin}. */
    static <T> T invoke(Origin origin, Supplier<T> operation) {
        val prior = IN_SOURCE.get();
        IN_SOURCE.set(origin);
        try {
            return operation.get();
        } finally {
            restore(prior);
        }
    }

    /**
     * A stream of a PIP whose every call runs as code of the PIP that feeds the
     * attribute subscription of {@code origin}. A PIP may do its work when its
     * stream is read instead of when it is called. A timed read is the timed read
     * of the stream of the PIP.
     */
    static <T> Stream<T> marked(Origin origin, Stream<T> stream) {
        return new Stream<>() {
            @Override
            public T awaitNext() throws InterruptedException {
                val prior = IN_SOURCE.get();
                IN_SOURCE.set(origin);
                try {
                    return stream.awaitNext();
                } finally {
                    restore(prior);
                }
            }

            @Override
            public T awaitNext(Duration timeout) throws InterruptedException, TimeoutException {
                val prior = IN_SOURCE.get();
                IN_SOURCE.set(origin);
                try {
                    return stream.awaitNext(timeout);
                } finally {
                    restore(prior);
                }
            }

            @Override
            public Poll<T> tryNext() {
                return invoke(origin, stream::tryNext);
            }

            @Override
            public void close() {
                invoke(origin, () -> {
                    stream.close();
                    return null;
                });
            }
        };
    }

    private static void restore(@Nullable Origin prior) {
        if (prior == null) {
            IN_SOURCE.remove();
        } else {
            IN_SOURCE.set(prior);
        }
    }

    static void close(Stream<?> stream) {
        invoke(() -> {
            stream.close();
            return null;
        });
    }
}
