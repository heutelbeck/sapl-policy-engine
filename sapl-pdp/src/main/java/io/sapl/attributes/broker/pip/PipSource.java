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

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.Value;
import io.sapl.api.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * A PIP as the source of one attribute subscription: the specification of its
 * attribute finder and the stream of the wrapped attribute finder for the
 * invocation. A delivery thread reads that stream and hands every value to the
 * attribute subscription.
 * <p>
 * A source that an attribute subscription is created for is connected to its
 * stream later, when the attribute finder was called. Exactly one delivery
 * thread reads a stream. It ends when its source is no longer the source of the
 * attribute subscription or the stream ends.
 */
@Slf4j
final class PipSource implements Source {

    private static final String DEBUG_DELIVERY_THREW     = "Delivering to attribute subscription {} threw: {}";
    private static final String DEBUG_STREAM_CLOSE_THREW = "Stream close threw: {}";

    private final AttributeSubscription                  owner;
    private final @Nullable AttributeFinderSpecification specification;

    private @Nullable Stream<Value> stream;
    private boolean                 started;
    private boolean                 closed;

    PipSource(AttributeSubscription owner, @Nullable AttributeFinderSpecification specification) {
        this(owner, specification, null);
    }

    PipSource(AttributeSubscription owner,
            @Nullable AttributeFinderSpecification specification,
            @Nullable Stream<Value> stream) {
        this.owner         = owner;
        this.specification = specification;
        this.stream        = stream;
    }

    @Override
    public @Nullable AttributeFinderSpecification specification() {
        return specification;
    }

    /**
     * Sets the stream of a source that was created without one.
     *
     * @return whether the stream was taken. A closed source refuses it, and the
     * caller closes the stream.
     */
    synchronized boolean connect(Stream<Value> connected) {
        if (closed) {
            return false;
        }
        stream = connected;
        return true;
    }

    /**
     * Tells a source that takes the place of another source that the attribute
     * subscription holds no value to keep. Its wrapper then writes the first value
     * placeholder like a wrapper that replaces nothing.
     */
    void stopAwaitingFirstValue() {
        Stream<Value> current;
        synchronized (this) {
            current = stream;
        }
        if (current instanceof ResilientWrappedAttributeFinder wrapped) {
            wrapped.stopAwaitingFirstValue();
        }
    }

    @Override
    public void start() {
        synchronized (this) {
            if (closed || started || stream == null) {
                return;
            }
            started = true;
            val bound = stream;
            Thread.startVirtualThread(() -> deliver(bound));
        }
    }

    @Override
    public void close() {
        Stream<Value> toClose;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed  = true;
            toClose = stream;
            stream  = null;
        }
        if (toClose != null) {
            try {
                toClose.close();
            } catch (RuntimeException e) {
                log.debug(DEBUG_STREAM_CLOSE_THREW, e.getMessage());
            }
        }
    }

    private void deliver(Stream<Value> bound) {
        while (owner.isSource(this)) {
            Value next;
            try {
                next = bound.awaitNext();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                log.debug(DEBUG_DELIVERY_THREW, owner.id(), e.getMessage());
                return;
            }
            if (next == null) {
                return;
            }
            owner.accept(this, next);
        }
    }
}
