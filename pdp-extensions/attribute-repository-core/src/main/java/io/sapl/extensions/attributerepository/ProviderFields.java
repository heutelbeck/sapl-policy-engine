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
package io.sapl.extensions.attributerepository;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Reads the settings of an attribute repository strictly: a setting of the
 * wrong kind is refused, never replaced by a default. Every message names the
 * setting. A whole number may also be written as a text, as settings from
 * environment variables are.
 *
 * @since 5.0.0
 */
@UtilityClass
public class ProviderFields {

    static final String ERROR_INVALID_DURATION = "The setting %s of the attribute repository must be an ISO-8601 duration such as P7D.";
    static final String ERROR_INVALID_NUMBER   = "The setting %s of the attribute repository must be a whole number from %d to %d.";
    static final String ERROR_INVALID_TEXT     = "The setting %s of the attribute repository must be a text.";
    static final String ERROR_MISSING_SETTING  = "The setting %s of the attribute repository is missing.";

    /**
     * @param settings the settings
     * @param key the name of the setting
     * @return the text of the setting, or {@code null} if the setting is missing
     * @throws IllegalArgumentException if the setting is not a text
     */
    public static @Nullable String text(ObjectValue settings, String key) {
        val value = settings.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof TextValue(var text)) {
            return text;
        }
        throw new IllegalArgumentException(ERROR_INVALID_TEXT.formatted(key));
    }

    /**
     * @param settings the settings
     * @param key the name of the setting
     * @return the text of the setting
     * @throws NullPointerException if the setting is missing
     * @throws IllegalArgumentException if the setting is not a text
     */
    public static String requiredText(ObjectValue settings, String key) {
        return Objects.requireNonNull(text(settings, key), () -> ERROR_MISSING_SETTING.formatted(key));
    }

    /**
     * @param settings the settings
     * @param key the name of the setting
     * @param least the least allowed number
     * @param greatest the greatest allowed number
     * @return the whole number of the setting, or {@code null} if the setting is
     * missing
     * @throws IllegalArgumentException if the setting is not a whole number from
     * the least to the greatest
     */
    public static @Nullable Integer wholeNumber(ObjectValue settings, String key, int least, int greatest) {
        val value = settings.get(key);
        if (value == null) {
            return null;
        }
        val whole = switch (value) {
        case NumberValue(var number) -> wholeOrNull(number);
        case TextValue(var text)     -> wholeOrNull(text);
        default                      -> null;
        };
        if (whole != null && whole >= least && whole <= greatest) {
            return whole;
        }
        throw new IllegalArgumentException(ERROR_INVALID_NUMBER.formatted(key, least, greatest));
    }

    /**
     * @param settings the settings
     * @param key the name of the setting
     * @param least the least allowed number
     * @param greatest the greatest allowed number
     * @return the whole number of the setting
     * @throws NullPointerException if the setting is missing
     * @throws IllegalArgumentException if the setting is not a whole number from
     * the least to the greatest
     */
    public static int requiredWholeNumber(ObjectValue settings, String key, int least, int greatest) {
        return Objects.requireNonNull(wholeNumber(settings, key, least, greatest),
                () -> ERROR_MISSING_SETTING.formatted(key));
    }

    private static @Nullable Integer wholeOrNull(BigDecimal number) {
        try {
            return number.intValueExact();
        } catch (ArithmeticException e) {
            return null;
        }
    }

    private static @Nullable Integer wholeOrNull(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Reads a retention, written as an ISO-8601 duration such as {@code P7D}
     * or {@code PT12H}.
     *
     * @param settings the settings
     * @param key the name of the setting
     * @param fallback the retention if the setting is missing
     * @return the retention
     * @throws IllegalArgumentException if the setting is not such a duration, or
     * not longer than zero or longer than ten years
     */
    public static Duration retention(ObjectValue settings, String key, Duration fallback) {
        val text = text(settings, key);
        if (text == null) {
            return fallback;
        }
        final Duration retention;
        try {
            retention = Duration.parse(text);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(ERROR_INVALID_DURATION.formatted(key));
        }
        Retention.millis(retention);
        return retention;
    }
}
