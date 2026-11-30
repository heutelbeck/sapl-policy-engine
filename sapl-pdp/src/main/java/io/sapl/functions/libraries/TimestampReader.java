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
package io.sapl.functions.libraries;

import lombok.experimental.UtilityClass;
import lombok.val;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Reads the timestamps of policies. A timestamp has seconds and an offset. A
 * leap second, accepted at the end of a UTC day, reads as the preceding second
 * with the same fraction.
 */
@UtilityClass
class TimestampReader {

    private static final String LEAP_SECOND        = "60";
    private static final long   LAST_SECOND_OF_DAY = 86_399L;
    private static final long   SECONDS_PER_DAY    = 86_400L;

    // A negative year has four or six digits and is not zero.
    private static final Pattern TIMESTAMP = Pattern
            .compile("((?:-(?:00)?(?!0000))?\\d{4}-\\d{2}-\\d{2}[Tt]\\d{2}:\\d{2}:)(\\d{2})(.*)");

    private static final Pattern FRACTION_AND_OFFSET = Pattern.compile("(?:\\.\\d{1,9})?(?:[Zz]|[+-]\\d{2}:\\d{2})");

    /**
     * @param text the text of a timestamp whose year has four digits and no sign
     * @return the instant, or empty if the text is no such timestamp
     */
    static Optional<Instant> read(String text) {
        return text.startsWith("-") ? Optional.empty() : readWithSignedYear(text);
    }

    /**
     * @param text the text of a timestamp, or of a date that stands for its midnight
     * at UTC, whose year may be negative
     * @return the instant, or empty if the text is neither
     */
    static Optional<Instant> readTimestampOrDate(String text) {
        return readWithSignedYear(text).or(() -> readWithSignedYear(text + "T00:00:00Z"));
    }

    private static Optional<Instant> readWithSignedYear(String text) {
        val matcher = TIMESTAMP.matcher(text);
        if (!matcher.matches() || !FRACTION_AND_OFFSET.matcher(matcher.group(3)).matches()) {
            return Optional.empty();
        }
        val leap   = LEAP_SECOND.equals(matcher.group(2));
        val second = leap ? "59" : matcher.group(2);
        try {
            val instant = OffsetDateTime.parse(matcher.group(1) + second + matcher.group(3)).toInstant();
            if (leap && Math.floorMod(instant.getEpochSecond(), SECONDS_PER_DAY) != LAST_SECOND_OF_DAY) {
                return Optional.empty();
            }
            return Optional.of(instant);
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }

}
