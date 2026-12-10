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
package io.sapl.attributes.libraries;

import io.sapl.api.model.Value;
import io.sapl.api.stream.Cancellable;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.TimeScheduler;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.val;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static io.sapl.attributes.libraries.TimePolicyInformationPoint.ERROR_CLOCK_RETURNED_NULL;
import static io.sapl.attributes.libraries.TimePolicyInformationPoint.ERROR_TIME_OUT_OF_RANGE;

/**
 * Tells whether a {@link LocalFact} holds in a time zone: once when the stream
 * is opened, and once whenever that changes.
 * <p>
 * Nothing is told from an assumed position of the clock. At every look the
 * clock is read, the answer is decided from the date and time the clocks of the
 * zone show then, and the next look is set to the next time at which the answer
 * can change. That is the next time the clocks show a date and time at which
 * the fact can change, or the next time the offset of the zone changes,
 * whichever is first. It is always a time after the one the clock tells. So a
 * clock that is behind the awaited time leads to a further look, and a clock
 * that is past it to the answer for the time it tells.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class LocalFactStream {

    private final LocalFact     fact;
    private final ZoneId        zone;
    private final Clock         clock;
    private final TimeScheduler scheduler;

    private final LatestSlotStream<Value>      out     = new LatestSlotStream<>();
    private final AtomicBoolean                stopped = new AtomicBoolean(false);
    private final AtomicReference<Value>       told    = new AtomicReference<>();
    private final AtomicReference<PendingLook> pending = new AtomicReference<>(new PendingLook(0L, Cancellable.NOOP));

    // The look of a number sets the look of the next number. The scheduler may run
    // that one before this one has stored its handle. The numbers tell which
    // handle is the later one.
    private record PendingLook(long setByLook, Cancellable handle) {

        PendingLook orLater(PendingLook other) {
            if (other.setByLook > setByLook) {
                return other;
            }
            return this;
        }
    }

    /**
     * @param fact the fact to tell
     * @param zone the time zone whose clocks the fact is about
     * @param clock the clock the time is read from
     * @param scheduler the scheduler that runs the later looks. It waits by the
     * same clock.
     * @return the stream. It ends with an error value when the clock tells no time
     * of the calendar. Closing it cancels the look that is set.
     */
    static Stream<Value> open(LocalFact fact, ZoneId zone, Clock clock, TimeScheduler scheduler) {
        val stream = new LocalFactStream(fact, zone, clock, scheduler);
        stream.out.onClose(stream::stop);
        stream.look(1L);
        return stream.out;
    }

    private void look(long number) {
        if (stopped.get()) {
            return;
        }
        try {
            val now = clock.instant();
            if (now == null) {
                endWith(Value.error(ERROR_CLOCK_RETURNED_NULL));
                return;
            }
            val local = now.atZone(zone).toLocalDateTime();
            val holds = Value.of(fact.holdsAt(local));
            val next  = nextLookAfter(now, local);
            if (!holds.equals(told.getAndSet(holds))) {
                out.put(holds);
            }
            val handle = scheduler.scheduleAt(next, () -> look(number + 1L));
            pending.accumulateAndGet(new PendingLook(number, handle), PendingLook::orLater);
            // A close racing this look has cancelled an earlier handle.
            if (stopped.get()) {
                handle.cancel();
            }
        } catch (DateTimeException outsideOfTheCalendar) {
            endWith(Value.error(ERROR_TIME_OUT_OF_RANGE));
        } catch (RuntimeException failure) {
            endWith(Value.error(failure));
        }
    }

    private Instant nextLookAfter(Instant now, LocalDateTime local) {
        val rules      = zone.getRules();
        val candidates = new TreeSet<Instant>();
        val transition = rules.nextTransition(now);
        if (transition != null) {
            candidates.add(transition.getInstant());
        }
        for (val change : fact.canChangeAt(local)) {
            // The clocks show a date and time once, never if they skip it, and twice if
            // they repeat it.
            for (val offset : rules.getValidOffsets(change)) {
                candidates.add(change.toInstant(offset));
            }
        }
        val next = candidates.higher(now);
        if (next == null) {
            throw new DateTimeException(ERROR_TIME_OUT_OF_RANGE);
        }
        return next;
    }

    private void endWith(Value error) {
        stopped.set(true);
        out.put(error);
        out.complete();
    }

    private void stop() {
        stopped.set(true);
        pending.get().handle().cancel();
    }
}
