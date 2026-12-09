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
package io.sapl.api.stream;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Factories for building {@link Stream}{@code <Value>} instances.
 * Helpers fall in two groups: pure constructors that emit a finite
 * sequence and complete, and producer-side wrappers that drive a
 * {@link LatestSlotStream} from a virtual-thread loop or an
 * external callback.
 *
 * <h3>Lifecycle contract</h3>
 * <p>
 * Helpers that drive a virtual-thread loop ({@link #concat},
 * {@link #poll}, {@link #fromBlockingSource}, {@link #map}) are
 * <strong>hot</strong>: the producer thread starts at the moment the
 * stream is constructed, before any consumer call. Callers
 * <strong>must</strong> {@link Stream#close()} the returned stream
 * when finished, otherwise the producer thread is leaked.
 * <p>
 * In SAPL the {@code AttributeBroker} owns each stream and closes
 * it when the consuming subscription releases. Helpers used outside
 * that path (tests, ad-hoc code) need explicit try-with-resources or
 * a manual {@code close()}.
 *
 * <h3>Threading</h3>
 * <p>
 * Blocking operations inside these streams (HTTP polling, MQTT
 * receive, {@link Stream#awaitNext()}) <strong>must not</strong>
 * run on a Reactor scheduler thread or a Netty event loop. SAPL
 * consumers run on dedicated virtual threads. The helpers themselves
 * also spawn virtual threads. Consumers that bridge from Reactor /
 * WebFlux are expected to spawn or hop onto a virtual thread before
 * calling {@code awaitNext()}.
 */
@UtilityClass
public class Streams {

    static final String ERROR_VALUES_NOT_COMPARABLE = "Comparing a value with its predecessor overflowed the stack. The value is most likely nested too deeply.";

    // A grid is counted in nanoseconds, which a long holds for about 292 years.
    private static final Duration LONGEST_GRID_INTERVAL = Duration.ofNanos(Long.MAX_VALUE);

    /**
     * Stream that emits {@code value} once and completes.
     *
     * @param value the value to emit
     * @return the stream
     */
    public static Stream<Value> just(Value value) {
        val out = new LatestSlotStream<Value>();
        out.put(value);
        out.complete();
        return out;
    }

    /**
     * Stream that emits a single error value carrying {@code message}
     * and completes.
     *
     * @param message the message of the error value
     * @return the stream
     */
    public static Stream<Value> error(String message) {
        return just(Value.error(message));
    }

    /**
     * Empty stream: completes immediately, never emits.
     *
     * @return the stream
     */
    public static Stream<Value> empty() {
        val out = new LatestSlotStream<Value>();
        out.complete();
        return out;
    }

    /**
     * Stream that emits {@code value} once at {@code when} and then
     * completes. If {@code when} is in the past, the value may be
     * delivered immediately.
     *
     * @param value the value to emit
     * @param when the instant to emit the value at
     * @param scheduler the scheduler that runs the emission
     * @return the stream
     */
    public static Stream<Value> scheduledAt(Value value, Instant when, TimeScheduler scheduler) {
        val out    = new LatestSlotStream<Value>();
        val cancel = scheduler.scheduleAt(when, () -> {
                       out.put(value);
                       out.complete();
                   });
        out.onClose(cancel::cancel);
        return out;
    }

    /**
     * Sequentially emits values from each given stream, in order. The
     * resulting stream completes when every source has completed.
     * Closing the resulting stream closes the currently active source
     * and prevents further sources from being consumed.
     * <p>
     * Hot: spawns one virtual thread that pumps each source in turn.
     * Caller must {@code close()} the returned stream to release the
     * pump thread, otherwise it is leaked.
     *
     * @param sources the streams to emit from, in order
     * @return the concatenated stream
     */
    @SafeVarargs
    public static Stream<Value> concat(Stream<Value>... sources) {
        val out     = new LatestSlotStream<Value>();
        val stopped = new AtomicBoolean(false);
        val pump    = EngineThreads.startVirtual(() -> {
                        try {
                            for (val source : sources) {
                                if (stopped.get()) {
                                    break;
                                }
                                pumpInto(source, out, stopped);
                            }
                        } catch (RuntimeException loopFailure) {
                            out.put(Value.error(messageOf(loopFailure)));
                        } finally {
                            out.complete();
                        }
                    });
        out.onClose(() -> {
            stopped.set(true);
            pump.interrupt();
            for (val source : sources) {
                source.close();
            }
        });
        return out;
    }

    /**
     * Stream that emits {@code source.get()} immediately, then again
     * every {@code interval} until closed. If {@code source} throws,
     * the exception's message is emitted as an error value and the
     * stream continues at the next interval. {@code interval} of zero
     * or negative emits as fast as possible.
     * <p>
     * Hot: spawns one virtual thread that calls {@code source} on a
     * loop. Caller must {@code close()} the returned stream to stop
     * the loop, otherwise the thread polls forever.
     *
     * @param interval the time between two calls of the source
     * @param source the supplier of the values
     * @return the polling stream
     */
    public static Stream<Value> poll(Duration interval, Supplier<Value> source) {
        val out     = new LatestSlotStream<Value>();
        val stopped = new AtomicBoolean(false);
        val thread  = EngineThreads.startVirtual(() -> {
                        try {
                            while (!stopped.get() && !Thread.currentThread().isInterrupted()) {
                                emitOnce(out, source);
                                val sleepMillis = interval.toMillis();
                                if (sleepMillis > 0L) {
                                    Thread.sleep(sleepMillis);
                                }
                            }
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        } finally {
                            out.complete();
                        }
                    });
        out.onClose(() -> {
            stopped.set(true);
            thread.interrupt();
        });
        return out;
    }

    /**
     * Stream that calls {@code next} in a loop on a virtual thread,
     * emitting each returned value. The loop terminates and the
     * stream completes when {@code next} returns {@code null}, when
     * the stream is closed, or when {@code next} throws.
     * <p>
     * Hot: spawns one virtual thread that calls {@code next} on a
     * loop. Caller must {@code close()} the returned stream to
     * interrupt the call, otherwise the thread blocks forever on
     * the next invocation.
     *
     * @param next the blocking call that returns the next value, or null at the end
     * @return the stream
     */
    public static Stream<Value> fromBlockingSource(Callable<Value> next) {
        val out     = new LatestSlotStream<Value>();
        val stopped = new AtomicBoolean(false);
        val thread  = EngineThreads.startVirtual(() -> {
                        try {
                            while (!stopped.get() && !Thread.currentThread().isInterrupted()) {
                                val value = next.call();
                                if (value == null) {
                                    break;
                                }
                                out.put(value);
                            }
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        } catch (Exception failure) {
                            out.put(Value.error(messageOf(failure)));
                        } finally {
                            out.complete();
                        }
                    });
        out.onClose(() -> {
            stopped.set(true);
            thread.interrupt();
        });
        return out;
    }

    /**
     * Bridges a callback-driven producer into a stream. The producer
     * is invoked once with two consumers: {@code emit} pushes a
     * value into the stream and {@code complete} signals end of
     * stream. The producer returns a cleanup {@link Runnable} that
     * the stream invokes on close.
     * <p>
     * This helper does not spawn a virtual thread itself, but the
     * producer typically registers async work (a WebSocket listener,
     * an MQTT subscription, a callback on a third-party SDK) that
     * persists. The cleanup {@link Runnable} returned by the
     * producer must release that work. The caller must {@code close()}
     * the returned stream to invoke it.
     * <p>
     * A synchronous throw from {@code producer.produce(...)} is not caught
     * here. It propagates so an enclosing retry layer can handle it. Attribute
     * sources built on this helper run under the broker's retrying
     * {@code AttributeStream}, which re-opens the source with backoff. A caller
     * not under such a wrapper must guard the producer itself.
     *
     * @param producer the producer that registers the callbacks
     * @return the stream
     */
    public static Stream<Value> fromCallback(CallbackProducer producer) {
        val out     = new LatestSlotStream<Value>();
        val cleanup = producer.produce(out::put, out::complete);
        out.onClose(cleanup);
        return out;
    }

    /**
     * Stream of values transformed by {@code mapper}. The mapper is
     * applied on a virtual thread that pulls from {@code source}.
     * Each transformed value is pushed into the latest-wins output
     * slot. The output stream completes when {@code source} completes
     * and is closed when either side closes. If {@code mapper}
     * throws, the exception's message is emitted as an error value
     * and the loop terminates.
     * <p>
     * Hot: spawns one virtual thread that pulls from {@code source}.
     * Caller must {@code close()} the returned stream, which also
     * closes {@code source}. Closing {@code source} directly is
     * also propagated and stops the pump.
     *
     * @param source the stream to transform
     * @param mapper the transformation of each value
     * @return the transformed stream
     */
    public static Stream<Value> map(Stream<Value> source, UnaryOperator<Value> mapper) {
        val out     = new LatestSlotStream<Value>();
        val stopped = new AtomicBoolean(false);
        val pump    = EngineThreads.startVirtual(() -> {
                        try {
                            while (!stopped.get()) {
                                val value = source.awaitNext();
                                if (value == null) {
                                    return;
                                }
                                out.put(mapper.apply(value));
                            }
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        } catch (RuntimeException failure) {
                            out.put(Value.error(messageOf(failure)));
                        } finally {
                            out.complete();
                            source.close();
                        }
                    });
        out.onClose(() -> {
            stopped.set(true);
            pump.interrupt();
            source.close();
        });
        return out;
    }

    /**
     * Stream that re-creates a fresh source from {@code sourceFactory}
     * each time the previous one completes, forwarding every value
     * into the output. Equivalent of Reactor's {@code .repeat()} for a
     * cold publisher. Runs until the output stream is closed.
     * <p>
     * Lazy: the loop does not start until the returned stream is first
     * read (the first {@link Stream#awaitNext()} or {@link Stream#tryNext()}).
     * This keeps the factory from running, and from scheduling time boundaries
     * against a stale clock, before a preceding source in an enclosing
     * {@link #concat} has completed. Once started it spawns one virtual thread
     * that drives the loop until the stream is closed. Caller must
     * {@code close()} the returned stream to stop the loop.
     *
     * @param sourceFactory the factory of the source streams
     * @return the repeating stream
     */
    public static Stream<Value> repeat(Supplier<Stream<Value>> sourceFactory) {
        val out     = new LatestSlotStream<Value>();
        val stopped = new AtomicBoolean(false);
        val started = new AtomicBoolean(false);
        val pumpRef = new AtomicReference<Thread>();

        final Runnable start = () -> {
            if (started.compareAndSet(false, true)) {
                pumpRef.set(EngineThreads.startVirtual(() -> {
                    try {
                        while (!stopped.get()) {
                            val source = sourceFactory.get();
                            pumpInto(source, out, stopped);
                        }
                    } catch (RuntimeException loopFailure) {
                        out.put(Value.error(messageOf(loopFailure)));
                    } finally {
                        out.complete();
                    }
                }));
            }
        };

        out.onClose(() -> {
            stopped.set(true);
            val pump = pumpRef.get();
            if (pump != null) {
                pump.interrupt();
            }
        });

        return new Stream<>() {
            @Override
            public Value awaitNext() throws InterruptedException {
                start.run();
                return out.awaitNext();
            }

            @Override
            public Poll<Value> tryNext() {
                start.run();
                return out.tryNext();
            }

            @Override
            public void close() {
                out.close();
            }
        };
    }

    /**
     * Defers construction of the underlying stream until the returned stream
     * is first read, then runs {@code sourceFactory} once on a virtual thread
     * and forwards its values. Use when building the source performs blocking
     * or IO work (for example a key-server fetch) that must not run on the
     * caller's thread: the {@code AttributeFinder.invoke} contract
     * requires invoke() to return promptly without blocking the broker.
     * <p>
     * Lazy: {@code sourceFactory} does not run until the first
     * {@link Stream#awaitNext()} or {@link Stream#tryNext()}. One-shot: unlike
     * {@link #repeat}, the factory runs a single time and the returned stream
     * completes when the factory's stream completes.
     *
     * @param sourceFactory the factory of the source stream
     * @return the deferred stream
     */
    public static Stream<Value> defer(Supplier<Stream<Value>> sourceFactory) {
        val out     = new LatestSlotStream<Value>();
        val stopped = new AtomicBoolean(false);
        val started = new AtomicBoolean(false);
        val pumpRef = new AtomicReference<Thread>();

        final Runnable start = () -> {
            if (started.compareAndSet(false, true)) {
                pumpRef.set(EngineThreads.startVirtual(() -> {
                    try {
                        pumpInto(sourceFactory.get(), out, stopped);
                    } catch (RuntimeException factoryFailure) {
                        out.put(Value.error(messageOf(factoryFailure)));
                    } finally {
                        out.complete();
                    }
                }));
            }
        };

        out.onClose(() -> {
            stopped.set(true);
            val pump = pumpRef.get();
            if (pump != null) {
                pump.interrupt();
            }
        });

        return new Stream<>() {
            @Override
            public Value awaitNext() throws InterruptedException {
                start.run();
                return out.awaitNext();
            }

            @Override
            public Poll<Value> tryNext() {
                start.run();
                return out.tryNext();
            }

            @Override
            public void close() {
                out.close();
            }
        };
    }

    /**
     * Distinct-until-changed wrapper. Emits values from {@code source}
     * but suppresses any value equal (per {@link Objects#equals}) to
     * its immediate predecessor. The first value is always emitted.
     * <p>
     * The caller supplies an {@code onError} mapper so a transient
     * source failure can surface as a domain value rather than a
     * silent completion: PIPs map to {@link Value#error(String)},
     * decision streams map to
     * {@code AuthorizationDecision.INDETERMINATE}, and so on.
     * <p>
     * A value that cannot be compared with its predecessor, because the
     * comparison overflows the stack, is replaced by the mapping of an
     * {@link IllegalStateException}, once for a run of such values. The
     * stream goes on with the values after it.
     * <p>
     * Hot: spawns one virtual thread that pulls from {@code source}.
     * Caller must {@code close()} the returned stream.
     *
     * @param <T> the value type carried by the streams
     * @param source the stream to filter
     * @param onError the mapping of a source failure to a value
     * @return the filtered stream
     */
    public static <T> Stream<T> distinctUntilChanged(Stream<T> source, Function<Exception, T> onError) {
        val out     = new LatestSlotStream<T>();
        val stopped = new AtomicBoolean(false);
        val pump    = EngineThreads.startVirtual(() -> {
                        T       previous             = null;
                        boolean uncomparableReported = false;
                        try {
                            while (!stopped.get()) {
                                val value = source.awaitNext();
                                if (value == null) {
                                    return;
                                }
                                uncomparableReported = passOn(out, value, previous, onError, uncomparableReported);
                                previous             = value;
                            }
                        } catch (InterruptedException expected) {
                            Thread.currentThread().interrupt();
                        } catch (RuntimeException sourceFailed) {
                            out.put(onError.apply(sourceFailed));
                        } finally {
                            out.complete();
                            source.close();
                        }
                    });
        out.onClose(() -> {
            stopped.set(true);
            pump.interrupt();
            source.close();
        });
        return out;
    }

    /**
     * Puts a value that differs from its predecessor. A value that cannot be
     * compared is reported once until a value can be compared again, so that a
     * run of such values does not repeat the failure. A repetition is
     * suppressed.
     *
     * @return whether the failure to compare is reported
     */
    private static <T> boolean passOn(LatestSlotStream<T> out, T value, @Nullable T previous,
            Function<Exception, T> onError, boolean uncomparableReported) {
        return switch (compare(value, previous)) {
        case CHANGED      -> {
            out.put(value);
            yield false;
        }
        case UNCOMPARABLE -> {
            if (!uncomparableReported) {
                out.put(onError.apply(new IllegalStateException(ERROR_VALUES_NOT_COMPARABLE)));
            }
            yield true;
        }
        case EQUAL        -> uncomparableReported;
        };
    }

    private enum Comparison {
        EQUAL,
        CHANGED,
        UNCOMPARABLE
    }

    /**
     * Compares a value with its predecessor. A value nested too deeply can
     * overflow the stack while it is compared. The stack has unwound when the
     * error is caught, so the two values count as uncomparable.
     */
    private static Comparison compare(Object value, @Nullable Object previous) {
        try {
            return Objects.equals(value, previous) ? Comparison.EQUAL : Comparison.CHANGED;
        } catch (StackOverflowError overflow) {
            return Comparison.UNCOMPARABLE;
        }
    }

    /**
     * Convenience overload for {@link Value} streams. Equivalent to
     * {@link #distinctUntilChanged(Stream, Function)} with the error
     * mapper {@code failure -> Value.error(messageOf(failure))}.
     *
     * @param source the stream to filter
     * @return the filtered stream
     */
    public static Stream<Value> distinctUntilChanged(Stream<Value> source) {
        return distinctUntilChanged(source, failure -> Value.error(messageOf(failure)));
    }

    /**
     * Stream that emits {@code source.get()} immediately, then again
     * every {@code interval} until closed, scheduling each subsequent
     * emission via {@code scheduler}. Use when deterministic test
     * advancement is required ({@code TestTimeScheduler}). The simpler
     * {@link #poll(Duration, Supplier)} uses real-time {@code sleep}
     * and is not deterministically testable.
     * <p>
     * The emissions keep a fixed grid: each is scheduled at the first
     * instant after now that lies a whole number of intervals after the
     * first emission. A tick that runs late therefore does not push the
     * later ones back, and ticks missed during a pause are skipped, not
     * emitted in a burst.
     * <p>
     * Hot: spawns nothing on its own but each tick reschedules itself
     * on {@code scheduler}. Caller must {@code close()} to cancel
     * pending ticks.
     *
     * @param interval the time between two emissions
     * @param source the supplier of the values
     * @param clock the clock the current time is read from
     * @param scheduler the scheduler that runs the ticks
     * @return the polling stream
     */
    public static Stream<Value> scheduledPoll(Duration interval, Supplier<Value> source, Clock clock,
            TimeScheduler scheduler) {
        val out          = new LatestSlotStream<Value>();
        val stopped      = new AtomicBoolean(false);
        val cancelHolder = new AtomicReference<>(Cancellable.NOOP);
        val start        = new AtomicReference<Instant>();
        val tick         = new AtomicReference<Runnable>();
        tick.set(() -> {
            if (stopped.get()) {
                return;
            }
            boolean supplierEmittedError = false;
            try {
                out.put(source.get());
            } catch (RuntimeException supplierFailure) {
                out.put(Value.error(messageOf(supplierFailure)));
                supplierEmittedError = true;
            }
            if (stopped.get()) {
                return;
            }
            try {
                val now = clock.instant();
                start.compareAndSet(null, now);
                val nextInstant = nextOnGrid(start.get(), interval, now);
                cancelHolder.set(scheduler.scheduleAt(nextInstant, tick.get()));
                // A close racing this reschedule cancels the prior handle. Cancel the
                // freshly stored one too so the scheduled tick cannot leak.
                if (stopped.get()) {
                    cancelHolder.get().cancel();
                }
            } catch (RuntimeException reschedulingFailure) {
                // Preserve the supplier's diagnostic (the user-visible error) by not
                // overwriting it in the latest-wins slot. If only rescheduling failed,
                // that error reaches the consumer.
                if (!supplierEmittedError) {
                    out.put(Value.error(messageOf(reschedulingFailure)));
                }
                stopped.set(true);
                out.complete();
            }
        });
        tick.get().run();
        out.onClose(() -> {
            stopped.set(true);
            cancelHolder.get().cancel();
            out.complete();
        });
        return out;
    }

    /**
     * Renders a Throwable as the string we put into an error
     * {@link Value}. Falls back to {@link Throwable#toString()} when
     * the throwable carries no message.
     */
    private static String messageOf(Throwable throwable) {
        return throwable.getMessage() == null ? throwable.toString() : throwable.getMessage();
    }

    private static void pumpInto(Stream<Value> source, LatestSlotStream<Value> out, AtomicBoolean stopped) {
        try {
            while (!stopped.get()) {
                val value = source.awaitNext();
                if (value == null) {
                    return;
                }
                out.put(value);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            source.close();
        }
    }

    private static void emitOnce(LatestSlotStream<Value> out, Supplier<Value> source) {
        try {
            out.put(source.get());
        } catch (RuntimeException failure) {
            out.put(Value.error(messageOf(failure)));
        }
    }

    /**
     * The first instant after {@code now} that lies a whole number of
     * intervals after {@code start}. A clock that was set back to before the
     * start still gets an instant at most one interval ahead. An interval that
     * is not positive, or too long to count in nanoseconds, has no grid: the
     * next instant is then one interval after now.
     */
    private static Instant nextOnGrid(Instant start, Duration interval, Instant now) {
        if (interval.isZero() || interval.isNegative() || interval.compareTo(LONGEST_GRID_INTERVAL) > 0) {
            return now.plus(interval);
        }
        val  intervalNanos = interval.toNanos();
        long sinceStart;
        try {
            sinceStart = Duration.between(start, now).toNanos();
        } catch (ArithmeticException tooFarFromStart) {
            return now.plus(interval);
        }
        return now.plusNanos(intervalNanos - Math.floorMod(sinceStart, intervalNanos));
    }

    /**
     * Producer signature for {@link Streams#fromCallback}. The
     * implementation must invoke {@code emit} for each value and
     * {@code complete} when no more values will follow. The returned
     * cleanup runs on stream close.
     */
    @FunctionalInterface
    public interface CallbackProducer {

        /**
         * Registers the callbacks of the producer.
         *
         * @param emit the consumer that pushes a value into the stream
         * @param complete the action that signals the end of the stream
         * @return the cleanup that runs on stream close
         */
        Runnable produce(Consumer<Value> emit, Runnable complete);
    }
}
