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

import lombok.val;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Month;
import java.util.List;
import java.util.Set;
import java.util.function.LongFunction;
import java.util.stream.LongStream;

/**
 * A fact about the date and time that the clocks of a time zone show, such as
 * "it is Monday". It depends on nothing else. So it begins or ceases to hold
 * only when the clocks come to show certain dates and times, or when the clocks
 * are changed.
 */
sealed interface LocalFact {

    /**
     * @param local the date and time the clocks show
     * @return whether the fact holds then
     */
    boolean holdsAt(LocalDateTime local);

    /**
     * @param local the date and time the clocks show
     * @return dates and times of which the first that is still ahead is the next at
     * which the fact can begin or cease to hold, as long as the clocks run on
     * without being changed
     * @throws DateTimeException if one of them is outside of the calendar
     */
    List<LocalDateTime> canChangeAt(LocalDateTime local);

    /**
     * The time of the day is in a window. The window includes the time at which it
     * opens and not the time at which it closes. A window that opens later in the
     * day than it closes is open over midnight.
     *
     * @param opens the time of the day at which the window opens
     * @param closes the time of the day at which the window closes, which is not
     * the time at which it opens
     */
    record TimeOfDay(LocalTime opens, LocalTime closes) implements LocalFact {

        @Override
        public boolean holdsAt(LocalDateTime local) {
            val time         = local.toLocalTime();
            val hasOpened    = !time.isBefore(opens);
            val hasNotClosed = time.isBefore(closes);
            if (opens.isBefore(closes)) {
                return hasOpened && hasNotClosed;
            }
            return hasOpened || hasNotClosed;
        }

        @Override
        public List<LocalDateTime> canChangeAt(LocalDateTime local) {
            val today    = local.toLocalDate();
            val tomorrow = today.plusDays(1);
            return List.of(today.atTime(opens), today.atTime(closes), tomorrow.atTime(opens), tomorrow.atTime(closes));
        }
    }

    /**
     * The day of the week is one of some days.
     *
     * @param days at least one and at most six days of the week
     */
    record DayOfWeekIn(Set<DayOfWeek> days) implements LocalFact {

        private static final long LAST_OTHER_DAY_OF_WEEK = 6L;

        public DayOfWeekIn {
            days = Set.copyOf(days);
        }

        @Override
        public boolean holdsAt(LocalDateTime local) {
            return days.contains(local.getDayOfWeek());
        }

        @Override
        public List<LocalDateTime> canChangeAt(LocalDateTime local) {
            return firstDayThatChanges(this, local, LAST_OTHER_DAY_OF_WEEK, local.toLocalDate()::plusDays);
        }
    }

    /**
     * The month is one of some months.
     *
     * @param months at least one and at most eleven months
     */
    record MonthIn(Set<Month> months) implements LocalFact {

        private static final long LAST_OTHER_MONTH = 11L;

        public MonthIn {
            months = Set.copyOf(months);
        }

        @Override
        public boolean holdsAt(LocalDateTime local) {
            return months.contains(local.getMonth());
        }

        @Override
        public List<LocalDateTime> canChangeAt(LocalDateTime local) {
            return firstDayThatChanges(this, local, LAST_OTHER_MONTH,
                    local.toLocalDate().withDayOfMonth(1)::plusMonths);
        }
    }

    /**
     * @param fact a fact that is the same throughout a day
     * @param local the date and time the clocks show
     * @param last the number of the last of the later days to consider
     * @param laterDay gives the later day of a number, counted from one
     * @return the midnight that begins the first of the later days on which the
     * fact is not as it is at {@code local}, or nothing if there is no such day
     */
    private static List<LocalDateTime> firstDayThatChanges(LocalFact fact, LocalDateTime local, long last,
            LongFunction<LocalDate> laterDay) {
        val holds = fact.holdsAt(local);
        return LongStream.rangeClosed(1L, last).mapToObj(laterDay).map(LocalDate::atStartOfDay)
                .filter(midnight -> fact.holdsAt(midnight) != holds).findFirst().stream().toList();
    }
}
