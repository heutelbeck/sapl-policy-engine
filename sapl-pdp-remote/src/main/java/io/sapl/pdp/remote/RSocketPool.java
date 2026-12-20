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

import static io.sapl.pdp.remote.RemotePdpRetry.backoffWithJitter;
import static java.lang.Math.floorMod;
import static java.util.stream.IntStream.range;
import static reactor.core.publisher.Mono.defer;
import static reactor.core.publisher.Mono.delay;
import static reactor.core.publisher.Mono.empty;
import static reactor.core.publisher.Mono.fromRunnable;
import static reactor.core.publisher.Mono.just;
import static reactor.util.retry.Retry.from;

import java.nio.channels.ClosedChannelException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import io.rsocket.RSocket;
import io.rsocket.exceptions.ConnectionCloseException;
import io.rsocket.exceptions.ConnectionErrorException;
import io.rsocket.exceptions.InvalidException;
import io.rsocket.exceptions.InvalidSetupException;
import io.rsocket.exceptions.RejectedResumeException;
import io.rsocket.exceptions.RejectedSetupException;
import io.rsocket.exceptions.UnsupportedSetupException;
import org.jspecify.annotations.Nullable;

import lombok.extern.slf4j.Slf4j;
import lombok.val;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The RSocket connections of a client to one node, one unless configured.
 * <p>
 * The first connection is opened at the first request, the others in the
 * background once it is open. A request goes to the open connection with the
 * fewest requests in flight, open streams included, and a stream stays on the
 * connection it was opened on. A connection that is closed is opened anew in
 * the background, with the backoff of the streams, while the others serve.
 * When no connection is open, the next request opens the first one anew and
 * waits for it.
 * <p>
 * A one-shot request whose connection ended before it answered is sent again
 * on another connection, at once, once more for each connection of the pool at
 * most. The opening of a stream is sent again in the same way until its first
 * item. After that a stream that fails subscribes again with its backoff.
 * <p>
 * A pool that may fall back from the SAPL binary format decides once whether
 * the node speaks the format. The node does not if it refuses a SETUP as
 * unsupported, or refuses a request as invalid before the connection answered
 * any, as a node does that reads protobuf whatever the data MIME type. The
 * refused connection is replaced by one in protobuf, the request is sent again
 * on it, and from then on every connection is opened in protobuf for as long as
 * the pool lives.
 */
@Slf4j
final class RSocketPool {

    static final String ERROR_REOPEN_FAILED       = "The PDP connection could not be reopened ({}). Retrying after a delay.";
    static final String WARN_FALLBACK_TO_PROTOBUF = "The PDP refused the SAPL binary format. This client speaks protobuf to it from now on.";

    private final Function<PayloadFormat, Mono<RSocket>> connect;
    private final PayloadFormat                          format;
    private final boolean                                mayFallBack;
    private final Slot[]                                 slots;
    private final int                                    firstBackoffMillis;
    private final int                                    maxBackOffMillis;
    private final RemotePdpLifecycle                     lifecycle     = new RemotePdpLifecycle();
    private final AtomicBoolean                          binaryRefused = new AtomicBoolean();
    // Where the search for the connection with the fewest requests in flight
    // starts, so that connections with as many take turns.
    private final AtomicInteger turn = new AtomicInteger();

    /**
     * @param connect opens a new connection in a format at each subscription,
     * within the timeout of the client
     * @param format the format the client asks for
     * @param mayFallBack whether the pool speaks protobuf to a node that refuses
     * the binary format
     * @param connections how many connections the pool holds, at least one
     * @param firstBackoffMillis the first wait before a closed connection is
     * opened anew after a failure
     * @param maxBackOffMillis the longest wait
     */
    RSocketPool(Function<PayloadFormat, Mono<RSocket>> connect,
            PayloadFormat format,
            boolean mayFallBack,
            int connections,
            int firstBackoffMillis,
            int maxBackOffMillis) {
        this.connect            = connect;
        this.format             = format;
        this.mayFallBack        = mayFallBack && format == PayloadFormat.BINARY;
        this.slots              = range(0, connections).mapToObj(index -> new Slot()).toArray(Slot[]::new);
        this.firstBackoffMillis = firstBackoffMillis;
        this.maxBackOffMillis   = maxBackOffMillis;
    }

    /**
     * Sends a one-shot request on the open connection with the fewest requests
     * in flight. It counts as in flight on it until it ends. If the connection
     * ends before it answers, the request is sent again on another one. If the
     * node refuses the binary format and the pool may fall back, the request is
     * sent again on a connection in protobuf.
     */
    <T> Mono<T> request(Function<Connection, Mono<T>> send) {
        return request(send, lease(), slots.length);
    }

    /**
     * Opens a stream on the open connection with the fewest requests in flight.
     * It stays on that connection and counts as in flight on it until it ends.
     * Until its first item, the stream is opened again like a one-shot request
     * is sent again: on another connection if its connection ends, and on a
     * connection in protobuf if the node refuses the binary format and the pool
     * may fall back.
     */
    <T> Flux<T> stream(Function<Connection, Flux<T>> open) {
        return stream(open, lease(), slots.length);
    }

    /**
     * Closes every connection and stops opening new ones.
     */
    void dispose() {
        lifecycle.close();
        for (val slot : slots) {
            slot.dispose();
        }
    }

    private <T> Mono<T> request(Function<Connection, Mono<T>> send, Mono<Lease> leasing, int resends) {
        return Mono.usingWhen(leasing, lease -> {
            val connection = lease.connection();
            return send.apply(connection).doOnNext(answer -> noteAnswered(connection)).onErrorResume(error -> {
                if (connection.refusesFormat(error)) {
                    return mayFallBack ? request(send, fallBack(lease), resends) : Mono.error(error);
                }
                if (resends > 0 && endsConnection(error) && !lifecycle.isClosed()) {
                    lease.slot().close(connection);
                    return request(send, lease(), resends - 1);
                }
                return Mono.error(error);
            });
        }, Lease::release);
    }

    private <T> Flux<T> stream(Function<Connection, Flux<T>> open, Mono<Lease> leasing, int resends) {
        return Flux.usingWhen(leasing, lease -> {
            val connection = lease.connection();
            val opened     = new AtomicBoolean();
            return open.apply(connection).doOnNext(item -> {
                opened.set(true);
                noteAnswered(connection);
            }).onErrorResume(error -> {
                if (opened.get()) {
                    return Flux.error(error);
                }
                if (connection.refusesFormat(error)) {
                    return mayFallBack ? stream(open, fallBack(lease), resends) : Flux.error(error);
                }
                if (resends > 0 && endsConnection(error) && !lifecycle.isClosed()) {
                    lease.slot().close(connection);
                    return stream(open, lease(), resends - 1);
                }
                return Flux.error(error);
            });
        }, Lease::release);
    }

    // Whether an error ends the connection rather than one request: the errors
    // of the setup and of the connection, and a connection found closed.
    private static boolean endsConnection(Throwable error) {
        return error instanceof ClosedChannelException || error instanceof InvalidSetupException
                || error instanceof UnsupportedSetupException || error instanceof RejectedSetupException
                || error instanceof RejectedResumeException || error instanceof ConnectionErrorException
                || error instanceof ConnectionCloseException;
    }

    private Mono<Lease> lease() {
        return defer(() -> {
            if (lifecycle.isClosed()) {
                return empty();
            }
            val leastBusy = leastBusy();
            if (leastBusy != null) {
                return just(leastBusy);
            }
            val first = slots[0];
            return open(first).doOnNext(connection -> reopenClosed()).map(connection -> Lease.on(first, connection));
        });
    }

    // Replaces the connection of a lease, on which the node refused the binary
    // format, with one in protobuf, unless another request has done so meanwhile.
    private Mono<Lease> fallBack(Lease refused) {
        return defer(() -> {
            if (lifecycle.isClosed()) {
                return empty();
            }
            if (binaryRefused.compareAndSet(false, true)) {
                log.warn(WARN_FALLBACK_TO_PROTOBUF);
            }
            val slot = refused.slot();
            slot.close(refused.connection());
            return open(slot).map(connection -> Lease.on(slot, connection));
        });
    }

    private static void noteAnswered(Connection connection) {
        if (!connection.answered().get()) {
            connection.answered().set(true);
        }
    }

    private @Nullable Lease leastBusy() {
        val        start          = floorMod(turn.getAndIncrement(), slots.length);
        Slot       best           = null;
        Connection bestConnection = null;
        var        fewest         = Integer.MAX_VALUE;
        var        foundClosed    = false;
        for (var offset = 0; offset < slots.length; offset++) {
            val slot       = slots[(start + offset) % slots.length];
            val inFlight   = slot.inFlight.get();
            val connection = slot.liveConnection();
            if (connection == null) {
                foundClosed = true;
            } else if (best == null || inFlight < fewest) {
                best           = slot;
                bestConnection = connection;
                fewest         = inFlight;
            }
        }
        if (best == null) {
            return null;
        }
        if (foundClosed) {
            reopenClosed();
        }
        return Lease.on(best, bestConnection);
    }

    // The open connection of the slot, or a new one. Requests that find none at
    // the same time share one attempt instead of each opening a socket.
    private Mono<Connection> open(Slot slot) {
        val live = slot.liveConnection();
        if (live != null) {
            return just(live);
        }
        return slot.connecting.updateAndGet(current -> current != null ? current : connectFor(slot));
    }

    private Mono<Connection> connectFor(Slot slot) {
        return defer(() -> {
            if (lifecycle.isClosed()) {
                return empty();
            }
            val connectionFormat = binaryRefused.get() ? PayloadFormat.PROTOBUF : format;
            return connect.apply(connectionFormat).doOnDiscard(RSocket.class, RSocket::dispose)
                    .map(socket -> new Connection(socket, connectionFormat));
        }).transform(lifecycle::untilClosed).doOnNext(connection -> slot.keepUnlessDisposed(connection, lifecycle))
                .doFinally(signal -> slot.connecting.set(null)).share();
    }

    // Opens each closed connection anew in the background, after a backoff after
    // each failure, unless the pool is disposed or another attempt is under way.
    private void reopenClosed() {
        for (val slot : slots) {
            if (!lifecycle.isClosed() && slot.liveConnection() == null && slot.reopening.compareAndSet(false, true)) {
                // Only shutdown ends the retry loop. No caller waits for a background connection.
                val failures = new AtomicLong();
                val reopen   = defer(() -> open(slot)).retryWhen(from(signals -> signals.concatMap(signal -> {
                                 if (lifecycle.isClosed()) {
                                     return Mono.error(signal.failure());
                                 }
                                 log.debug(ERROR_REOPEN_FAILED, signal.failure().getClass().getSimpleName());
                                 return delay(backoffWithJitter(failures.incrementAndGet(), firstBackoffMillis,
                                         maxBackOffMillis));
                             })))
                        .doFinally(signal -> slot.reopening.set(false)).subscribe(ignored -> {}, ignored -> {});
                slot.replaceReopener(reopen);
            }
        }
    }

    /**
     * An open connection of the pool, the format its SETUP named, and whether the
     * node has answered a request on it, which shows that it reads the format.
     */
    record Connection(RSocket socket, PayloadFormat format, AtomicBoolean answered, AtomicInteger references) {

        Connection(RSocket socket, PayloadFormat format) {
            // The slot owns one reference until the connection is replaced.
            this(socket, format, new AtomicBoolean(), new AtomicInteger(1));
        }

        private void release() {
            if (references.decrementAndGet() == 0) {
                socket.dispose();
            }
        }

        /**
         * Whether an error shows that the node does not speak the binary format of
         * the connection: it refused the SETUP as unsupported, or a request as
         * invalid before it answered any.
         */
        private boolean refusesFormat(Throwable error) {
            return format == PayloadFormat.BINARY && (error instanceof UnsupportedSetupException
                    || (error instanceof InvalidException && !answered.get()));
        }
    }

    /**
     * The place of one connection in the pool.
     */
    private static final class Slot {

        private final AtomicReference<@Nullable Connection>       connection = new AtomicReference<>();
        private final AtomicReference<@Nullable Mono<Connection>> connecting = new AtomicReference<>();
        private final AtomicReference<@Nullable Disposable>       reopener   = new AtomicReference<>();
        private final AtomicBoolean                               reopening  = new AtomicBoolean();
        private final AtomicInteger                               inFlight   = new AtomicInteger();

        @Nullable
        private Connection liveConnection() {
            val current = connection.get();
            return current != null && !current.socket().isDisposed() ? current : null;
        }

        // A connection that arrives after disposal cannot survive shutdown.
        private void keepUnlessDisposed(Connection opened, RemotePdpLifecycle lifecycle) {
            connection.set(opened);
            if (lifecycle.isClosed() && connection.compareAndSet(opened, null)) {
                opened.socket().dispose();
            }
        }

        private void close(Connection ended) {
            if (connection.compareAndSet(ended, null)) {
                ended.release();
            }
        }

        private void replaceReopener(Disposable reopen) {
            val previous = reopener.getAndSet(reopen);
            if (previous != null) {
                previous.dispose();
            }
        }

        private void dispose() {
            val reopen = reopener.getAndSet(null);
            if (reopen != null) {
                reopen.dispose();
            }
            connecting.set(null);
            val current = connection.getAndSet(null);
            if (current != null) {
                current.socket().dispose();
            }
        }
    }

    /**
     * A connection with a request in flight on it, until it is released.
     */
    private record Lease(Slot slot, Connection connection) {

        private static Lease on(Slot slot, Connection connection) {
            connection.references().incrementAndGet();
            slot.inFlight.incrementAndGet();
            return new Lease(slot, connection);
        }

        private Mono<Void> release() {
            return fromRunnable(() -> {
                slot.inFlight.decrementAndGet();
                connection.release();
            });
        }
    }
}
