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
package io.sapl.schema;

import static io.sapl.schema.Ascii.isDigit;
import static java.lang.Math.floorMod;
import static java.time.Year.isLeap;

import java.time.Month;

import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Checks a string against the date-time, full-date and full-time productions
 * of RFC 3339, within the limits of the timestamps that the time functions of
 * SAPL read: an offset of at most 18 hours and at most nine digits of a
 * fraction of a second. A second 60 is accepted at the end of any day of UTC.
 */
@UtilityClass
class DateTime {
    private static final int MINUTES_PER_DAY     = 24 * 60;
    private static final int MAX_OFFSET_MINUTES  = 18 * 60;
    private static final int MAX_FRACTION_DIGITS = 9;
    // The lengths of 2024-01-01 and of the shortest time 00:00:00Z.
    private static final int DATE_LENGTH          = 10;
    private static final int SHORTEST_TIME_LENGTH = 9;
    private static final int INVALID_OFFSET       = Integer.MIN_VALUE;
    // What digits and minutes return for a text that holds no such number.
    private static final int INVALID_DIGITS  = -1;
    private static final int INVALID_MINUTES = -1;
    // The length of an offset +00:00 and the place of its colon, both counted with its sign.
    private static final int OFFSET_LENGTH = 6;
    private static final int OFFSET_COLON  = 3;
    // Where the parts of the fixed date layout 2024-01-01 start.
    private static final int YEAR  = 0;
    private static final int MONTH = 5;
    private static final int DAY   = 8;
    // Where the parts of the fixed time layout 00:00:00 start, counted from the start of the time.
    private static final int MINUTE       = 3;
    private static final int SECOND       = 6;
    private static final int AFTER_SECOND = 8;

    /** @return whether the string is a date, a T, and a time with an offset */
    static boolean acceptsDateTime(String text) {
        return text.length() >= DATE_LENGTH + 1 + SHORTEST_TIME_LENGTH && hasAnyCharacterAt(text, DATE_LENGTH, "Tt")
                && startsWithDate(text) && endsWithTime(text, DATE_LENGTH + 1);
    }

    /** @return whether the string is a date of the calendar */
    static boolean acceptsDate(String text) {
        return text.length() == DATE_LENGTH && startsWithDate(text);
    }

    /** @return whether the string is a time with an offset */
    static boolean acceptsTime(String text) {
        return text.length() >= SHORTEST_TIME_LENGTH && endsWithTime(text, 0);
    }

    /** @return whether the text starts with a date of the calendar. The text holds at least the length of a date. */
    private static boolean startsWithDate(String text) {
        val year  = digits(text, YEAR, 4);
        val month = digits(text, MONTH, 2);
        val day   = digits(text, DAY, 2);
        if (text.charAt(MONTH - 1) != '-' || text.charAt(DAY - 1) != '-' || year < 0 || month < 1 || month > 12) {
            return false;
        }
        return day >= 1 && day <= Month.of(month).length(isLeap(year));
    }

    /**
     * @return whether a time with an offset starts at the given index and
     * ends the text. The text holds at least the shortest time from there.
     */
    private static boolean endsWithTime(String text, int start) {
        if (text.charAt(start + MINUTE - 1) != ':' || text.charAt(start + SECOND - 1) != ':') {
            return false;
        }
        val localMinutesSinceMidnight = minutes(text, start);
        val second                    = digits(text, start + SECOND, 2);
        val offsetStart               = offsetStartOf(text, start + AFTER_SECOND);
        if (localMinutesSinceMidnight < 0 || second < 0 || second > 60 || offsetStart >= text.length()) {
            return false;
        }
        val offset = offsetMinutes(text, offsetStart);
        if (offset == INVALID_OFFSET) {
            return false;
        }
        return second < 60 || isLastMinuteOfUtcDay(localMinutesSinceMidnight - offset);
    }

    // An offset can place the minute on the day before or after.
    private static boolean isLastMinuteOfUtcDay(int utcMinutes) {
        return floorMod(utcMinutes, MINUTES_PER_DAY) == MINUTES_PER_DAY - 1;
    }

    private static int offsetMinutes(String text, int offsetStart) {
        if (text.length() == offsetStart + 1 && hasAnyCharacterAt(text, offsetStart, "Zz")) {
            return 0;
        }
        if (text.length() != offsetStart + OFFSET_LENGTH || !hasAnyCharacterAt(text, offsetStart, "+-")
                || text.charAt(offsetStart + OFFSET_COLON) != ':') {
            return INVALID_OFFSET;
        }
        val minutes = minutes(text, offsetStart + 1);
        if (minutes < 0 || minutes > MAX_OFFSET_MINUTES) {
            return INVALID_OFFSET;
        }
        if (text.charAt(offsetStart) == '-') {
            return -minutes;
        }
        return minutes;
    }

    private static boolean hasAnyCharacterAt(String text, int index, String choices) {
        return choices.indexOf(text.charAt(index)) >= 0;
    }

    /**
     * @return where the offset starts behind the second and its fraction, or
     * the length of the text if the fraction has no digit or too many. The
     * text holds at least one character behind the second.
     */
    private static int offsetStartOf(String text, int afterSecond) {
        if (text.charAt(afterSecond) != '.') {
            return afterSecond;
        }
        val firstFractionDigit = afterSecond + 1;
        var index              = firstFractionDigit;
        while (index < text.length() && isDigit(text.charAt(index))) {
            index++;
        }
        val fractionDigits = index - firstFractionDigit;
        if (fractionDigits == 0 || fractionDigits > MAX_FRACTION_DIGITS) {
            return text.length();
        }
        return index;
    }

    private static int minutes(String text, int start) {
        val hours   = digits(text, start, 2);
        val minutes = digits(text, start + MINUTE, 2);
        if (hours < 0 || hours > 23 || minutes < 0 || minutes > 59) {
            return INVALID_MINUTES;
        }
        return 60 * hours + minutes;
    }

    private static int digits(String text, int start, int count) {
        var result = 0;
        for (var index = start; index < start + count; index++) {
            if (!isDigit(text.charAt(index))) {
                return INVALID_DIGITS;
            }
            result = result * 10 + text.charAt(index) - '0';
        }
        return result;
    }
}
