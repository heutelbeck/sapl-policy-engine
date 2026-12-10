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

import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.Poll;
import io.sapl.api.model.Value;
import io.sapl.api.stream.Cancellable;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.TimeScheduler;
import io.sapl.api.test.stream.MutableClock;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.api.test.stream.TestTimeScheduler;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * What the attributes of the time of the day, the day of the week and the month
 * tell over time. A course lists what an attribute tells when it is opened and
 * when the clock shows each later time: {@code time=true}, {@code time=false},
 * or {@code time=nothing} where it tells no value.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("TimePolicyInformationPoint attributes of the local time and the calendar")
class TimePolicyInformationPointLocalAttributesTests {

    private static final String APIA      = "Pacific/Apia";
    private static final String BERLIN    = "Europe/Berlin";
    private static final String GOOSE_BAY = "America/Goose_Bay";
    private static final String NOTHING   = "nothing";
    private static final String SANTIAGO  = "America/Santiago";
    private static final String TORONTO   = "America/Toronto";

    @FunctionalInterface
    private interface Attribute {
        Stream<Value> openOn(TimePolicyInformationPoint pip);
    }

    private record Time(MutableClock clock, TestTimeScheduler scheduler, TimePolicyInformationPoint pip) {

        static Time at(Instant start) {
            val clock     = new MutableClock(start);
            val scheduler = new TestTimeScheduler(start);
            return new Time(clock, scheduler, new TimePolicyInformationPoint(clock, scheduler));
        }

        void is(Instant now) {
            clock.setInstant(now);
            scheduler.advanceTo(now);
        }
    }

    private static Attribute localTimeIsAfter(String checkpoint) {
        return pip -> pip.localTimeIsAfter(Value.of(checkpoint));
    }

    private static Attribute localTimeIsAfter(String checkpoint, String zone) {
        return pip -> pip.localTimeIsAfter(Value.of(checkpoint), Value.of(zone));
    }

    private static Attribute localTimeIsBefore(String checkpoint, String zone) {
        return pip -> pip.localTimeIsBefore(Value.of(checkpoint), Value.of(zone));
    }

    private static Attribute localTimeIsBetween(String start, String end) {
        return pip -> pip.localTimeIsBetween(Value.of(start), Value.of(end));
    }

    private static Attribute localTimeIsBetween(String start, String end, String zone) {
        return pip -> pip.localTimeIsBetween(Value.of(start), Value.of(end), Value.of(zone));
    }

    private static Attribute weekdayIn(String day) {
        return pip -> pip.weekdayIn(Value.ofArray(Value.of(day)));
    }

    private static Attribute weekdayIn(String day, String zone) {
        return pip -> pip.weekdayIn(Value.ofArray(Value.of(day)), Value.of(zone));
    }

    private static Attribute dayOfWeekBetween(String start, String end) {
        return pip -> pip.dayOfWeekBetween(Value.of(start), Value.of(end));
    }

    private static Attribute monthIn(String... months) {
        return pip -> pip.monthIn(Value.ofArray(Arrays.stream(months).map(Value::of).toArray(Value[]::new)));
    }

    private static Attribute monthBetween(long start, long end, String zone) {
        return pip -> pip.monthBetween(Value.of(start), Value.of(end), Value.of(zone));
    }

    private static Instant timeOf(String step) {
        return Instant.parse(step.substring(0, step.indexOf('=')));
    }

    private static void assertCourse(Attribute attribute, List<String> course) {
        val time = Time.at(timeOf(course.getFirst()));
        try (val stream = attribute.openOn(time.pip)) {
            for (val step : course) {
                time.is(timeOf(step));
                assertTold(stream, step);
            }
        }
    }

    private static void assertTold(Stream<Value> stream, String step) {
        val told = step.substring(step.indexOf('=') + 1);
        if (!NOTHING.equals(told)) {
            StreamAssertions.assertThat(stream).as(step).awaitsNext(Value.of(Boolean.parseBoolean(told)));
        }
        assertTellsNothing(stream, step);
    }

    private static void assertTellsNothing(Stream<Value> stream, String step) {
        assertThat(stream.tryNext()).as("no further value at %s", step).isInstanceOf(Poll.Empty.class);
    }

    @Nested
    @DisplayName("over ordinary days and months")
    class OrdinaryDays {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("tells a change once, at the time it holds from")
        void whenAnAnswerChangesThenItIsToldOnceAtThatTime(String scenario, Attribute attribute, List<String> course) {
            assertCourse(attribute, course);
        }

        static List<Arguments> whenAnAnswerChangesThenItIsToldOnceAtThatTime() {
            return List.of(
                    arguments("a time of the day that the clock shows exactly is reached", localTimeIsAfter("12:00"),
                            List.of("2021-11-08T12:00:00Z=true", "2021-11-08T23:59:59.999999998Z=nothing",
                                    "2021-11-08T23:59:59.999999999Z=false", "2021-11-09T11:59:59.999999999Z=nothing",
                                    "2021-11-09T12:00:00Z=true")),
                    arguments("a window that the clock shows the end of is over", localTimeIsBetween("09:00", "17:00"),
                            List.of("2021-11-08T17:00:00Z=false", "2021-11-09T08:59:59.999999999Z=nothing",
                                    "2021-11-09T09:00:00Z=true", "2021-11-09T16:59:59.999999999Z=nothing",
                                    "2021-11-09T17:00:00Z=false")),
                    arguments("the working days end when Saturday begins", dayOfWeekBetween("MONDAY", "FRIDAY"),
                            List.of("2021-11-08T13:00:00Z=true", "2021-11-12T23:59:59.999999999Z=nothing",
                                    "2021-11-13T00:00:00Z=false", "2021-11-14T23:59:59.999999999Z=nothing",
                                    "2021-11-15T00:00:00Z=true")),
                    arguments("the summer begins with June", monthIn("JUNE", "JULY", "AUGUST"),
                            List.of("2021-11-08T13:00:00Z=false", "2022-05-31T23:59:59.999999999Z=nothing",
                                    "2022-06-01T00:00:00Z=true", "2022-08-31T23:59:59.999999999Z=nothing",
                                    "2022-09-01T00:00:00Z=false")),
                    arguments("a change of the clocks of the time zone tells nothing by itself",
                            monthBetween(11, 2, BERLIN),
                            List.of("2021-11-08T13:00:00Z=true", "2022-02-28T22:59:59.999999999Z=nothing",
                                    "2022-02-28T23:00:00Z=false", "2022-03-27T01:00:00Z=nothing",
                                    "2022-10-30T01:00:00Z=nothing", "2022-10-31T22:59:59.999999999Z=nothing",
                                    "2022-10-31T23:00:00Z=true")));
        }
    }

    @Nested
    @DisplayName("when the clock is past the time the attribute waited for")
    class ClockPastTheAwaitedTime {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("tells what holds at the time the clock shows")
        void whenClockIsPastTheAwaitedTimeThenAttributeTellsWhatHoldsThen(String scenario, Attribute attribute,
                List<String> course) {
            assertCourse(attribute, course);
        }

        static List<Arguments> whenClockIsPastTheAwaitedTimeThenAttributeTellsWhatHoldsThen() {
            return List.of(
                    arguments("the clock stands at the last nanosecond of the day", localTimeIsAfter("12:00"),
                            List.of("2021-11-08T13:00:00Z=true", "2021-11-08T23:59:59.999999999Z=false",
                                    "2021-11-09T12:00:00Z=true")),
                    arguments("the clock has passed midnight: the day that has begun still has its noon",
                            localTimeIsAfter("12:00"),
                            List.of("2021-11-08T13:00:00Z=true", "2021-11-09T00:00:00Z=false",
                                    "2021-11-09T12:00:00Z=true", "2021-11-09T23:59:59.999999999Z=false",
                                    "2021-11-10T12:00:00Z=true")),
                    arguments("the clock moves on to the morning after a window without a jump",
                            localTimeIsBetween("09:00", "17:00"),
                            List.of("2021-11-08T10:00:00Z=true", "2021-11-08T17:00:00Z=false",
                                    "2021-11-09T07:00:00Z=nothing")),
                    arguments("the clock jumps three days on, to a morning before the window opens",
                            localTimeIsBetween("09:00", "17:00"),
                            List.of("2021-11-08T10:00:00Z=true", "2021-11-11T07:00:00Z=false",
                                    "2021-11-11T09:00:00Z=true")),
                    arguments("the clock jumps three days on, into the window of that day",
                            localTimeIsBetween("09:00", "17:00"),
                            List.of("2021-11-08T07:00:00Z=false", "2021-11-11T12:00:00Z=true",
                                    "2021-11-11T17:00:00Z=false")),
                    arguments("the clock jumps a day on to the same time of the day: the answer is the same",
                            localTimeIsBetween("09:00", "17:00"),
                            List.of("2021-11-08T10:00:00Z=true", "2021-11-09T10:00:00Z=nothing",
                                    "2021-11-09T17:00:00Z=false")),
                    arguments("the clock jumps into the night of a window over midnight",
                            localTimeIsBetween("22:00", "06:00"),
                            List.of("2021-11-08T12:00:00Z=false", "2021-11-10T03:00:00Z=true",
                                    "2021-11-10T06:00:00Z=false", "2021-11-10T22:00:00Z=true")),
                    arguments("the clock jumps to other days of the week", weekdayIn("MONDAY"),
                            List.of("2021-11-08T13:00:00Z=true", "2021-11-10T10:00:00Z=false",
                                    "2022-01-17T10:00:00Z=true", "2022-11-07T10:00:00Z=nothing")),
                    arguments("the clock jumps to other months", monthIn("NOVEMBER"),
                            List.of("2021-11-08T13:00:00Z=true", "2021-11-10T10:00:00Z=nothing",
                                    "2022-01-17T10:00:00Z=false", "2022-11-07T10:00:00Z=true")),
                    arguments("the clock jumps over the months outside of a range", monthBetween(11, 2, BERLIN),
                            List.of("2021-11-08T13:00:00Z=true", "2022-01-17T10:00:00Z=nothing",
                                    "2022-11-07T10:00:00Z=nothing")));
        }
    }

    @Nested
    @DisplayName("when the clocks of a time zone skip or repeat an hour")
    class HoursSkippedOrRepeated {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("on 2021-03-28 in Berlin, 02:00 to 03:00 skipped at 01:00 UTC, a time in the skipped hour is passed when the clocks jump")
        void whenClocksSkipAnHourThenATimeOfTheDayInItIsPassedWhenTheyJump(String scenario, Attribute attribute,
                List<String> course) {
            assertCourse(attribute, course);
        }

        static List<Arguments> whenClocksSkipAnHourThenATimeOfTheDayInItIsPassedWhenTheyJump() {
            return List.of(
                    arguments("on the day after, it is before 02:30 until 02:30", localTimeIsBefore("02:30", BERLIN),
                            List.of("2021-03-29T00:00:00Z=true", "2021-03-29T00:30:00Z=false")),
                    arguments("at 03:00 it is no longer before 02:30", localTimeIsBefore("02:30", BERLIN),
                            List.of("2021-03-28T00:30:00Z=true", "2021-03-28T00:59:59Z=nothing",
                                    "2021-03-28T01:00:00Z=false", "2021-03-28T01:30:00Z=nothing")),
                    arguments("at 03:00 it is after 02:30", localTimeIsAfter("02:30", BERLIN),
                            List.of("2021-03-28T00:30:00Z=false", "2021-03-28T00:59:59Z=nothing",
                                    "2021-03-28T01:00:00Z=true", "2021-03-28T01:30:00Z=nothing")),
                    arguments("on the day after, 03:05 is between 02:30 and 03:10",
                            localTimeIsBetween("02:30", "03:10", BERLIN),
                            List.of("2021-03-29T00:00:00Z=false", "2021-03-29T01:05:00Z=true")),
                    arguments("the rest of a window after the skipped hour is in the window",
                            localTimeIsBetween("02:30", "03:10", BERLIN),
                            List.of("2021-03-28T00:30:00Z=false", "2021-03-28T01:00:00Z=true",
                                    "2021-03-28T01:05:00Z=nothing", "2021-03-28T01:10:00Z=false",
                                    "2021-03-29T00:30:00Z=true")),
                    arguments("a window within the skipped hour does not open on that day",
                            localTimeIsBetween("02:15", "02:45", BERLIN),
                            List.of("2021-03-28T00:30:00Z=false", "2021-03-28T01:00:00Z=nothing",
                                    "2021-03-28T23:00:00Z=nothing", "2021-03-29T00:15:00Z=true")),
                    arguments("a year whose changes come from the rule of the zone, 2040-03-25",
                            localTimeIsAfter("02:30", BERLIN), List.of("2040-03-25T00:30:00Z=false",
                                    "2040-03-25T00:59:59Z=nothing", "2040-03-25T01:00:00Z=true")));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("a time in a repeated hour is passed in each pass")
        void whenClocksRepeatAnHourThenATimeOfTheDayInItIsPassedInEachPass(String scenario, Attribute attribute,
                List<String> course) {
            assertCourse(attribute, course);
        }

        // On 2021-10-31 the clocks of Berlin go back from 03:00 to 02:00 at 01:00 UTC.
        // On 2021-04-04 the clocks of Santiago go back from 24:00 to 23:00 at 03:00 UTC.
        static List<Arguments> whenClocksRepeatAnHourThenATimeOfTheDayInItIsPassedInEachPass() {
            return List.of(
                    arguments("in the first pass it is after 02:30 at 02:40", localTimeIsAfter("02:30", BERLIN),
                            List.of("2021-10-31T00:10:00Z=false", "2021-10-31T00:40:00Z=true")),
                    arguments("at 02:10 of the second pass it is not after 02:30", localTimeIsAfter("02:30", BERLIN),
                            List.of("2021-10-31T00:40:00Z=true", "2021-10-31T01:10:00Z=false")),
                    arguments("02:30 is reached in both passes", localTimeIsAfter("02:30", BERLIN),
                            List.of("2021-10-31T00:10:00Z=false", "2021-10-31T00:30:00Z=true",
                                    "2021-10-31T01:00:00Z=false", "2021-10-31T01:30:00Z=true",
                                    "2021-10-31T22:59:59.999999999Z=false")),
                    arguments("it is before 02:30 again when the second pass begins",
                            localTimeIsBefore("02:30", BERLIN),
                            List.of("2021-10-31T00:10:00Z=true", "2021-10-31T00:30:00Z=false",
                                    "2021-10-31T01:00:00Z=true", "2021-10-31T01:30:00Z=false")),
                    arguments("a window within the repeated hour opens in both passes",
                            localTimeIsBetween("02:15", "02:45", BERLIN),
                            List.of("2021-10-31T00:00:00Z=false", "2021-10-31T00:15:00Z=true",
                                    "2021-10-31T00:45:00Z=false", "2021-10-31T01:15:00Z=true",
                                    "2021-10-31T01:45:00Z=false")),
                    arguments("the last hour of a day passes twice", localTimeIsAfter("23:30", SANTIAGO),
                            List.of("2021-04-04T02:00:00Z=false", "2021-04-04T02:30:00Z=true",
                                    "2021-04-04T02:59:59.999999999Z=false", "2021-04-04T03:00:00Z=nothing",
                                    "2021-04-04T03:30:00Z=true", "2021-04-04T03:59:59.999999999Z=false")));
        }
    }

    @Nested
    @DisplayName("when a time zone leaves out a day or begins it twice")
    class DaysLeftOutOrBegunTwice {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("follows the day the clocks of the zone show")
        void whenADayIsLeftOutOrBeginsTwiceThenAttributeFollowsTheDayTheClocksShow(String scenario, Attribute attribute,
                List<String> course) {
            assertCourse(attribute, course);
        }

        // Samoa went from Thursday 2011-12-29 to Saturday 2011-12-31 at 10:00 UTC.
        // In Goose Bay the clocks went back from 00:01 to 23:01 at 03:01 UTC on
        // 2010-11-07: Sunday began at 03:00 UTC and again at 04:00 UTC.
        // In Toronto the clocks went from 23:30 to 00:30 at 04:30 UTC on 1919-03-31,
        // so that Monday had no midnight.
        static List<Arguments> whenADayIsLeftOutOrBeginsTwiceThenAttributeFollowsTheDayTheClocksShow() {
            return List.of(
                    arguments("Saturday begins when Samoa leaves out Friday", weekdayIn("SATURDAY", APIA),
                            List.of("2011-12-29T22:00:00Z=false", "2011-12-30T10:00:00Z=true")),
                    arguments("Saturday is told once before the clocks of Goose Bay go back over midnight",
                            weekdayIn("SATURDAY", GOOSE_BAY), List.of("2010-11-07T02:30:00Z=true")),
                    arguments("Saturday is told once in the hour Goose Bay repeats over midnight",
                            weekdayIn("SATURDAY", GOOSE_BAY),
                            List.of("2010-11-07T03:30:00Z=true", "2010-11-07T04:00:00Z=false")),
                    arguments("Sunday begins twice in Goose Bay", weekdayIn("SATURDAY", GOOSE_BAY),
                            List.of("2010-11-07T02:00:00Z=true", "2010-11-07T03:00:00Z=false",
                                    "2010-11-07T03:01:00Z=true", "2010-11-07T04:00:00Z=false")),
                    arguments("a Monday without a midnight begins when the clocks of Toronto jump into it",
                            weekdayIn("MONDAY", TORONTO), List.of("1919-03-30T12:00:00Z=false",
                                    "1919-03-31T04:29:59Z=nothing", "1919-03-31T04:30:00Z=true")));
        }

        @Test
        @DisplayName("never tells the Friday that Samoa left out, and tells the next one")
        void whenATimeZoneLeavesOutADayThenThatDayIsNeverTold() {
            val time = Time.at(Instant.parse("2011-12-29T22:00:00Z"));
            try (val friday = weekdayIn("FRIDAY", APIA).openOn(time.pip);
                    val saturday = weekdayIn("SATURDAY", APIA).openOn(time.pip)) {
                StreamAssertions.assertThat(friday).awaitsNext(Value.FALSE);
                StreamAssertions.assertThat(saturday).awaitsNext(Value.FALSE);
                time.is(Instant.parse("2011-12-30T10:00:00Z"));
                StreamAssertions.assertThat(saturday).awaitsNext(Value.TRUE);
                assertTellsNothing(friday, "the change from Thursday to Saturday");
                time.is(Instant.parse("2012-01-05T09:59:59.999999999Z"));
                assertTellsNothing(friday, "the end of the Thursday after");
                time.is(Instant.parse("2012-01-05T10:00:00Z"));
                StreamAssertions.assertThat(friday).awaitsNext(Value.TRUE);
            }
        }
    }

    @Nested
    @DisplayName("when a policy names a time zone")
    class TimeZoneNames {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("refuses a name that starts with SystemV/ as a time zone it does not know")
        void whenNameOfTimeZoneStartsWithSystemVThenItIsRefusedAsAnUnknownTimeZone(String name,
                Function<String, Attribute> inTimeZone) {
            val time = Time.at(Instant.parse("2021-11-08T13:00:00Z"));
            val zone = "SystemV/EST5";
            try (val stream = inTimeZone.apply(zone).openOn(time.pip)) {
                StreamAssertions.assertThat(stream)
                        .awaitsNext(Value.error(TimePolicyInformationPoint.ERROR_TIMEZONE_INVALID.formatted(zone)))
                        .awaitsCompletion();
            }
        }

        static List<Arguments> whenNameOfTimeZoneStartsWithSystemVThenItIsRefusedAsAnUnknownTimeZone() {
            return List.of(inTimeZone("localTimeIsAfter", zone -> localTimeIsAfter("12:00", zone)),
                    inTimeZone("localTimeIsBefore", zone -> localTimeIsBefore("12:00", zone)),
                    inTimeZone("localTimeIsBetween", zone -> localTimeIsBetween("09:00", "17:00", zone)),
                    inTimeZone("weekdayIn", zone -> weekdayIn("MONDAY", zone)),
                    inTimeZone("dayOfWeekBetween",
                            zone -> pip -> pip.dayOfWeekBetween(Value.of("MONDAY"), Value.of("FRIDAY"),
                                    Value.of(zone))),
                    inTimeZone("monthIn",
                            zone -> pip -> pip.monthIn(Value.ofArray(Value.of("NOVEMBER")), Value.of(zone))),
                    inTimeZone("monthBetween", zone -> monthBetween(11, 2, zone)));
        }

        private static Arguments inTimeZone(String name, Function<String, Attribute> inTimeZone) {
            return arguments(name, inTimeZone);
        }
    }

    @Nested
    @DisplayName("when the clock cannot be read as a time of the calendar")
    class ClockOutsideOfTheCalendar {

        static List<Arguments> attributes() {
            return List.of(arguments("localTimeIsAfter", localTimeIsAfter("12:00")),
                    arguments("localTimeIsBefore in a time zone", localTimeIsBefore("12:00", BERLIN)),
                    arguments("localTimeIsBetween", localTimeIsBetween("09:00", "17:00")),
                    arguments("weekdayIn", weekdayIn("MONDAY")),
                    arguments("dayOfWeekBetween", dayOfWeekBetween("MONDAY", "FRIDAY")),
                    arguments("monthIn", monthIn("NOVEMBER")),
                    arguments("monthBetween in a time zone", monthBetween(11, 2, BERLIN)));
        }

        @MethodSource("attributes")
        @ParameterizedTest(name = "{0}")
        @DisplayName("is an error and ends when it is opened at such a time")
        void whenOpenedAtATimeOutsideOfTheCalendarThenAttributeIsAnErrorAndEnds(String name, Attribute attribute) {
            val time = Time.at(Instant.MAX);
            try (val stream = attribute.openOn(time.pip)) {
                StreamAssertions.assertThat(stream)
                        .awaitsNext(Value.error(TimePolicyInformationPoint.ERROR_TIME_OUT_OF_RANGE)).awaitsCompletion();
            }
        }

        @MethodSource("attributes")
        @ParameterizedTest(name = "{0}")
        @DisplayName("is an error and ends when the clock jumps to such a time")
        void whenClockJumpsToATimeOutsideOfTheCalendarThenAttributeIsAnErrorAndEnds(String name, Attribute attribute) {
            val time = Time.at(Instant.parse("2021-11-08T13:00:00Z"));
            try (val stream = attribute.openOn(time.pip)) {
                StreamAssertions.assertThat(stream)
                        .awaitsNext(first -> assertThat(first).isInstanceOf(BooleanValue.class));
                time.is(Instant.MAX);
                StreamAssertions.assertThat(stream)
                        .awaitsNext(Value.error(TimePolicyInformationPoint.ERROR_TIME_OUT_OF_RANGE)).awaitsCompletion();
            }
        }

        @Test
        @DisplayName("is an error and ends when the clock tells no time at a later look")
        void whenClockTellsNoTimeAtALaterLookThenAttributeIsAnErrorAndEnds(@Mock Clock clock) {
            val start = Instant.parse("2021-11-08T13:00:00Z");
            when(clock.getZone()).thenReturn(ZoneOffset.UTC);
            when(clock.instant()).thenReturn(start, (Instant) null);
            val scheduler = new TestTimeScheduler(start);
            try (val stream = localTimeIsAfter("12:00").openOn(new TimePolicyInformationPoint(clock, scheduler))) {
                StreamAssertions.assertThat(stream).awaitsNext(Value.TRUE);
                scheduler.advanceTo(Instant.parse("2021-11-09T00:00:00Z"));
                StreamAssertions.assertThat(stream)
                        .awaitsNext(Value.error(TimePolicyInformationPoint.ERROR_CLOCK_RETURNED_NULL))
                        .awaitsCompletion();
            }
        }
    }

    @Nested
    @DisplayName("when the scheduler refuses to wait")
    class SchedulerFailures {

        @Test
        @DisplayName("is an error and ends when the scheduler refuses the next look")
        void whenSchedulerRefusesTheNextLookThenAttributeIsAnErrorAndEnds(@Mock TimeScheduler scheduler) {
            val refusal = new RejectedExecutionException("The scheduler is shut down.");
            when(scheduler.scheduleAt(any(), any())).thenThrow(refusal);
            val clock = new MutableClock(Instant.parse("2021-11-08T13:00:00Z"));
            try (val stream = localTimeIsAfter("12:00").openOn(new TimePolicyInformationPoint(clock, scheduler))) {
                StreamAssertions.assertThat(stream).awaitsNext(Value.error(refusal)).awaitsCompletion();
            }
        }
    }

    @Nested
    @DisplayName("when its stream is closed")
    class Closing {

        private static final Instant AFTERNOON = Instant.parse("2021-11-08T13:00:00Z");
        private static final Instant MIDNIGHT  = Instant.parse("2021-11-09T00:00:00Z");

        @Captor
        private ArgumentCaptor<Runnable> nextLook;

        @Test
        @DisplayName("waits for nothing any more")
        void whenStreamIsClosedThenNothingStaysScheduled() {
            val time      = Time.at(AFTERNOON);
            val stream    = localTimeIsAfter("12:00").openOn(time.pip);
            val whileOpen = time.scheduler.pendingCount();
            stream.close();
            assertThat(List.of(whileOpen, time.scheduler.pendingCount())).isEqualTo(List.of(1, 0));
        }

        @Test
        @DisplayName("waits for nothing any more, also when the awaited time passed while the look was set")
        void whenTheAwaitedTimePassedWhileTheLookWasSetThenClosingStillCancelsTheNextLook(@Mock Clock clock) {
            val beforeNoon = Instant.parse("2021-11-08T11:59:59Z");
            val afterNoon  = Instant.parse("2021-11-08T12:00:01Z");
            when(clock.getZone()).thenReturn(ZoneOffset.UTC);
            when(clock.instant()).thenReturn(beforeNoon, afterNoon);
            // The scheduler is past noon already, so it runs the look at noon at once.
            val scheduler = new TestTimeScheduler(afterNoon);
            val stream    = localTimeIsAfter("12:00").openOn(new TimePolicyInformationPoint(clock, scheduler));
            val whileOpen = scheduler.pendingCount();
            stream.close();
            assertThat(List.of(whileOpen, scheduler.pendingCount())).isEqualTo(List.of(1, 0));
        }

        @Test
        @DisplayName("sets no further look when the scheduler still runs the one it could not cancel")
        void whenSchedulerStillRunsALookAfterTheCloseThenNoFurtherLookIsSet(@Mock TimeScheduler scheduler) {
            when(scheduler.scheduleAt(any(), any())).thenReturn(Cancellable.NOOP);
            val clock  = new MutableClock(AFTERNOON);
            val stream = localTimeIsAfter("12:00").openOn(new TimePolicyInformationPoint(clock, scheduler));
            verify(scheduler).scheduleAt(any(), nextLook.capture());
            stream.close();
            clock.setInstant(MIDNIGHT);
            nextLook.getValue().run();
            verifyNoMoreInteractions(scheduler);
        }

        @Test
        @DisplayName("cancels the look that was being set while it was closed")
        void whenStreamIsClosedWhileALookIsSetThenThatLookIsCancelled(@Mock TimeScheduler scheduler,
                @Mock Cancellable lookSetDuringTheClose) {
            val opened = new AtomicReference<Stream<Value>>();
            when(scheduler.scheduleAt(any(), any())).thenReturn(Cancellable.NOOP).thenAnswer(setting -> {
                opened.get().close();
                return lookSetDuringTheClose;
            });
            val clock = new MutableClock(AFTERNOON);
            opened.set(localTimeIsAfter("12:00").openOn(new TimePolicyInformationPoint(clock, scheduler)));
            verify(scheduler).scheduleAt(any(), nextLook.capture());
            clock.setInstant(MIDNIGHT);
            nextLook.getValue().run();
            verify(lookSetDuringTheClose).cancel();
        }
    }
}
