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

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.Optional;

/**
 * Reads the names of the time zones of policies. The time functions and the
 * time attributes share it, so that a name one of them reads is a name all of
 * them read.
 * <p>
 * A time zone is named as in the time zone database, such as
 * {@code Europe/Berlin}, or by its offset from UTC, such as {@code +01:00}.
 * The names under {@code SystemV/} are not read. The JDK still has them, the
 * time zone database does not.
 */
@UtilityClass
public class TimeZoneReader {

    private static final String PREFIX_OF_NAMES_ONLY_THE_JDK_HAS = "SystemV/";

    /**
     * @param name the name of a time zone
     * @return the time zone, or empty if no time zone has this name
     */
    public static Optional<ZoneId> read(String name) {
        if (name.startsWith(PREFIX_OF_NAMES_ONLY_THE_JDK_HAS)) {
            return Optional.empty();
        }
        try {
            return Optional.of(ZoneId.of(name));
        } catch (DateTimeException unknownName) {
            return Optional.empty();
        }
    }
}
