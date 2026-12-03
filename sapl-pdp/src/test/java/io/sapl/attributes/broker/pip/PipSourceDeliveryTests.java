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

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import io.sapl.api.stream.Stream;
import lombok.val;

/**
 * Domain requirements for the delivery thread of a PIP source across a change of the source. A swap
 * replaces the source stream. The contract is that exactly one delivery thread drives a
 * stream, the superseded delivery thread terminates instead of migrating onto the new
 * stream, and no delivery thread accumulates over repeated changes of the source.
 */
@DisplayName("The delivery thread is bound to its stream across a change of the source")
class PipSourceDeliveryTests {

    private static final AttributeAccessContext EMPTY_CONTEXT = new AttributeAccessContext(Value.EMPTY_OBJECT,
            Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);

    private static final Duration HOLD  = Duration.ofMillis(400);
    private static final Duration LIMIT = Duration.ofSeconds(3);

    private static AttributeFinderInvocation invocation() {
        return new AttributeFinderInvocation("test-pdp", "test.attr", List.of(),
                new AttributeOptions(Duration.ofSeconds(1), Duration.ofMillis(100), Duration.ofMillis(100),
                        Duration.ZERO, 0L, false),
                EMPTY_CONTEXT);
    }

    private static AttributeSubscription attributeSubscriptionReading(Stream<Value> source, Consumer<Value> onValue) {
        return new AttributeSubscription(invocation(), source, null, InstantSource.system(), onValue);
    }

    /**
     * Changes the source the way the broker does. The new stream keeps the
     * attribute binding, the previous stream is closed, and the delivery thread of the new
     * stream is started.
     */
    private static void changeSource(AttributeSubscription attributeSubscription, Stream<Value> stream) {
        attributeSubscription.changeSource(new PipSource(attributeSubscription, null, stream),
                attributeSubscription.attributeBinding()).close();
        attributeSubscription.start();
    }

    /**
     * Test stream whose {@code awaitNext} blocks until a value is emitted or the
     * stream is closed. Records the distinct threads that consume it and the peak
     * concurrent consumers, so a second delivery thread on the same stream is observable.
     */
    private static final class ControllableStream implements Stream<Value> {

        private static final Object POISON = new Object();

        private final LinkedBlockingQueue<Object> queue             = new LinkedBlockingQueue<>();
        private final Set<Long>                   consumerThreadIds = ConcurrentHashMap.newKeySet();
        private final AtomicInteger               concurrent        = new AtomicInteger();
        private final AtomicInteger               maxConcurrent     = new AtomicInteger();
        private final AtomicInteger               awaitCalls        = new AtomicInteger();
        private final AtomicInteger               closeCalls        = new AtomicInteger();

        @Override
        public Value awaitNext() throws InterruptedException {
            awaitCalls.incrementAndGet();
            consumerThreadIds.add(Thread.currentThread().threadId());
            val active = concurrent.incrementAndGet();
            maxConcurrent.accumulateAndGet(active, Math::max);
            try {
                val taken = queue.take();
                return taken == POISON ? null : (Value) taken;
            } finally {
                concurrent.decrementAndGet();
            }
        }

        @Override
        public Poll<Value> tryNext() {
            val taken = queue.poll();
            if (taken == null) {
                return Poll.empty();
            }
            return taken == POISON ? Poll.done() : Poll.value((Value) taken);
        }

        @Override
        public void close() {
            closeCalls.incrementAndGet();
            queue.offer(POISON);
        }

        void emit(Value value) {
            queue.offer(value);
        }

        int distinctConsumers() {
            return consumerThreadIds.size();
        }

        boolean isDrained() {
            return queue.isEmpty();
        }
    }

    @Test
    @DisplayName("a delivery thread caught between values during a change of the source exits instead of moving on to the new stream")
    void whenASourceChangeRacesTheDeliveryThreadThenTheOldDeliveryThreadDoesNotMoveToTheNewStream() {
        val published = new CopyOnWriteArrayList<Value>();
        val parked    = new CountDownLatch(1);
        val firstSeen = new CountDownLatch(1);
        // Park the delivery thread in the onValue handler after it pulls its first value:
        // this places it exactly between awaitNext returning and its next loop.
        Consumer<Value> onValue               = value -> {
                                                  published.add(value);
                                                  if (firstSeen.getCount() > 0) {
                                                      firstSeen.countDown();
                                                      try {
                                                          parked.await();
                                                      } catch (InterruptedException e) {
                                                          Thread.currentThread().interrupt();
                                                      }
                                                  }
                                              };
        val             oldStream             = new ControllableStream();
        val             newStream             = new ControllableStream();
        val             attributeSubscription = attributeSubscriptionReading(oldStream, onValue);
        attributeSubscription.start();

        oldStream.emit(Value.TRUE);
        await().atMost(LIMIT).until(() -> firstSeen.getCount() == 0);

        changeSource(attributeSubscription, newStream);
        parked.countDown();

        await().atMost(LIMIT).until(() -> newStream.awaitCalls.get() >= 1);
        await().during(HOLD).atMost(LIMIT).untilAsserted(() -> assertThat(newStream.distinctConsumers()).isEqualTo(1));
        assertThat(newStream.maxConcurrent.get()).isEqualTo(1);

        attributeSubscription.close();
    }

    @Test
    @DisplayName("the old delivery thread delivers the value it already pulled once, then exits without reading the old stream again")
    void whenTheSourceChangesAfterAPullThenTheValueIsDeliveredOnceAndTheOldDeliveryThreadExits() {
        val published = new CopyOnWriteArrayList<Value>();
        val parked    = new CountDownLatch(1);
        val firstSeen = new CountDownLatch(1);
        // Park the delivery thread in the handler right after it pulls its first value, placing
        // it between awaitNext returning and its next loop iteration.
        Consumer<Value> onValue               = value -> {
                                                  published.add(value);
                                                  if (firstSeen.getCount() > 0) {
                                                      firstSeen.countDown();
                                                      try {
                                                          parked.await();
                                                      } catch (InterruptedException e) {
                                                          Thread.currentThread().interrupt();
                                                      }
                                                  }
                                              };
        val             oldStream             = new ControllableStream();
        val             newStream             = new ControllableStream();
        val             attributeSubscription = attributeSubscriptionReading(oldStream, onValue);
        attributeSubscription.start();

        oldStream.emit(Value.TRUE);
        await().atMost(LIMIT).until(() -> firstSeen.getCount() == 0);
        val oldAwaitCallsAtChange = oldStream.awaitCalls.get();

        changeSource(attributeSubscription, newStream);
        parked.countDown();

        // The value pulled before the change of the source is published exactly once as the trailing
        // emit. The superseded delivery thread then exits on the next loop guard and never awaits
        // the old stream again.
        await().atMost(LIMIT).until(() -> published.contains(Value.TRUE));
        await().during(HOLD).atMost(LIMIT)
                .untilAsserted(() -> assertThat(oldStream.awaitCalls.get()).isEqualTo(oldAwaitCallsAtChange));
        assertThat(published).containsExactly(Value.TRUE);

        attributeSubscription.close();
    }

    @Test
    @DisplayName("after a swap only the new delivery thread consumes the new stream and its values are published")
    void whenTheSourceChangesThenTheNewStreamHasOneConsumerAndItsValuesAreDelivered() {
        val published             = new CopyOnWriteArrayList<Value>();
        val oldStream             = new ControllableStream();
        val newStream             = new ControllableStream();
        val attributeSubscription = attributeSubscriptionReading(oldStream, published::add);
        attributeSubscription.start();
        await().atMost(LIMIT).until(() -> oldStream.awaitCalls.get() >= 1);

        changeSource(attributeSubscription, newStream);
        await().atMost(LIMIT).until(() -> newStream.awaitCalls.get() >= 1);
        newStream.emit(Value.of("after-swap"));
        await().atMost(LIMIT).until(() -> published.contains(Value.of("after-swap")));

        assertThat(oldStream.closeCalls.get()).isGreaterThanOrEqualTo(1);
        assertThat(newStream.distinctConsumers()).isEqualTo(1);
        assertThat(newStream.maxConcurrent.get()).isEqualTo(1);

        attributeSubscription.close();
    }

    @Test
    @DisplayName("repeated swaps do not accumulate delivery threads and the final stream has exactly one consumer")
    void whenTheSourceChangesManyTimesThenNoDeliveryThreadsAccumulate() {
        val attributeSubscription = attributeSubscriptionReading(new ControllableStream(), value -> {});
        attributeSubscription.start();
        ControllableStream current = new ControllableStream();
        for (var i = 0; i < 20; i++) {
            current = new ControllableStream();
            changeSource(attributeSubscription, current);
        }
        val finalStream = current;
        await().atMost(LIMIT).until(() -> finalStream.awaitCalls.get() >= 1);
        await().during(HOLD).atMost(LIMIT)
                .untilAsserted(() -> assertThat(finalStream.distinctConsumers()).isEqualTo(1));
        assertThat(finalStream.maxConcurrent.get()).isEqualTo(1);

        attributeSubscription.close();
    }

    @Test
    @DisplayName("close terminates the delivery thread - it consumes nothing further")
    void whenClosedThenDeliveryThreadExits() {
        val stream                = new ControllableStream();
        val attributeSubscription = attributeSubscriptionReading(stream, value -> {});
        attributeSubscription.start();
        await().atMost(LIMIT).until(() -> stream.awaitCalls.get() >= 1);

        attributeSubscription.close();

        assertThat(attributeSubscription.isClosed()).isTrue();
        assertThat(stream.closeCalls.get()).isGreaterThanOrEqualTo(1);
        val callsAtClose = stream.awaitCalls.get();
        await().during(HOLD).atMost(LIMIT)
                .untilAsserted(() -> assertThat(stream.awaitCalls.get()).isEqualTo(callsAtClose));
    }

    @Test
    @DisplayName("values from a single stream are published in order by the one delivery thread")
    void whenSingleStreamThenValuesPublishedInOrder() {
        val published             = new CopyOnWriteArrayList<Value>();
        val stream                = new ControllableStream();
        val attributeSubscription = attributeSubscriptionReading(stream, published::add);
        attributeSubscription.start();

        stream.emit(Value.of("a"));
        stream.emit(Value.of("b"));
        stream.emit(Value.of("c"));
        await().atMost(LIMIT).until(() -> published.size() >= 3);

        assertThat(published).containsExactly(Value.of("a"), Value.of("b"), Value.of("c"));
        assertThat(stream.maxConcurrent.get()).isEqualTo(1);

        attributeSubscription.close();
    }

    /**
     * When a PIP is unloaded and nothing else serves the invocation, the broker
     * leaves the attribute subscription without a source and binds UNDEFINED. The
     * delivery thread of the unloaded PIP can still be running at that moment. A value it
     * pulls afterwards must neither replace UNDEFINED nor reach the subscribers,
     * otherwise they would see a value of a PIP that is already unloaded.
     */
    @Nested
    @DisplayName("an attribute subscription left without a source ignores a delivery thread that is still running")
    class SourceRemoved {

        private static final AttributeBinding UNDEFINED = new AttributeBinding(Value.UNDEFINED, Instant.EPOCH);
        private static final Value            STALE     = Value.of("stale-after-unload");

        @Test
        @DisplayName("a value the delivery thread pulls after the source was removed is not passed on to subscribers")
        void whenDeliveryThreadEmitsAfterTheSourceWasRemovedThenStaleValueNotPassedOn() {
            val published             = new CopyOnWriteArrayList<Value>();
            val stream                = new ControllableStream();
            val attributeSubscription = attributeSubscriptionReading(stream, published::add);
            attributeSubscription.start();
            await().atMost(LIMIT).until(() -> stream.awaitCalls.get() >= 1);

            // The stream is not closed yet, so its delivery thread is still parked in awaitNext.
            attributeSubscription.changeSource(NoSource.INSTANCE, Optional.of(UNDEFINED));
            stream.emit(STALE);
            await().atMost(LIMIT).until(stream::isDrained);

            await().during(HOLD).atMost(LIMIT).untilAsserted(() -> assertThat(published).doesNotContain(STALE));

            stream.close();
            attributeSubscription.close();
        }

        @Test
        @DisplayName("UNDEFINED remains the attribute binding after the delivery thread pulls a value")
        void whenDeliveryThreadEmitsAfterTheSourceWasRemovedThenAttributeBindingStaysUndefined() {
            val stream                = new ControllableStream();
            val attributeSubscription = attributeSubscriptionReading(stream, value -> {});
            attributeSubscription.start();
            await().atMost(LIMIT).until(() -> stream.awaitCalls.get() >= 1);

            attributeSubscription.changeSource(NoSource.INSTANCE, Optional.of(UNDEFINED));
            stream.emit(STALE);
            await().atMost(LIMIT).until(stream::isDrained);

            await().during(HOLD).atMost(LIMIT)
                    .untilAsserted(() -> assertThat(attributeSubscription.attributeBinding()).containsSame(UNDEFINED));

            stream.close();
            attributeSubscription.close();
        }
    }
}
