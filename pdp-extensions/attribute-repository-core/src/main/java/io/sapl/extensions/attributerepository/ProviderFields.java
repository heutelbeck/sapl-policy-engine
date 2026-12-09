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

import java.time.Duration;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.convert.DurationStyle;

import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Reads the fields of a database instance strictly: a missing or blank
 * required field or a value out of its range is refused, never replaced by a
 * default. Every message names the field, but never its value.
 *
 * @since 5.0.0
 */
@UtilityClass
public class ProviderFields {

    static final String ERROR_BLANK_FIELD            = "The field %s must not be blank.";
    static final String ERROR_MISSING_FIELD          = "The field %s is missing.";
    static final String ERROR_NOT_A_DURATION         = "The field %s must be a duration with its unit, such as 7d, 12h or P7D.";
    static final String ERROR_NUMBER_OUT_OF_RANGE    = "The field %s must be a whole number from %d to %d.";
    static final String ERROR_RETENTION_OUT_OF_RANGE = "The field %s must be longer than zero and at most %d days.";

    /** A number without a unit, which leaves open whether it counts days or milliseconds. */
    private static final Pattern WITHOUT_UNIT = Pattern.compile("[+-]?\\d+");

    /**
     * Binds the fields of an instance to a record. A field the record does not
     * have is left to the other fields of the instance, and the factory refuses
     * a field nobody binds.
     *
     * @param settings the fields of the instance
     * @param type the record of the fields
     * @param <T> the type of the record
     * @return the record, with {@code null} for every field that is missing
     * @throws org.springframework.boot.context.properties.bind.BindException if
     * a field has a value of the wrong type
     */
    public static <T> T bind(Binder settings, Class<T> type) {
        return settings.bindOrCreate(ConfigurationPropertyName.EMPTY, Bindable.of(type), null);
    }

    /**
     * @param value the value of a field
     * @param field the name of the field
     * @param <T> the type of the value
     * @return the value
     * @throws InvalidSettingsException if the field is missing, or is a text
     * that is blank
     */
    public static <T> T required(@Nullable T value, String field) {
        if (value == null) {
            throw new InvalidSettingsException(ERROR_MISSING_FIELD.formatted(field));
        }
        if (value instanceof String text && text.isBlank()) {
            throw new InvalidSettingsException(ERROR_BLANK_FIELD.formatted(field));
        }
        return value;
    }

    /**
     * @param value the value of a field
     * @param field the name of the field
     * @param least the least allowed number
     * @param greatest the greatest allowed number
     * @return the value
     * @throws InvalidSettingsException if the value is not from the least to
     * the greatest
     */
    public static int inRange(int value, String field, int least, int greatest) {
        if (value < least || value > greatest) {
            throw new InvalidSettingsException(ERROR_NUMBER_OUT_OF_RANGE.formatted(field, least, greatest));
        }
        return value;
    }

    /**
     * @param text the value of a field, or {@code null} if it is missing: a
     * duration with its unit, such as {@code 7d}, {@code 12h} or {@code P7D}
     * @param field the name of the field
     * @param fallback the retention if the field is missing
     * @return the retention
     * @throws InvalidSettingsException if the text is no duration or a number
     * without a unit, or the retention is not longer than zero or longer than
     * ten years
     */
    public static Duration retention(@Nullable String text, String field, Duration fallback) {
        if (text == null) {
            return fallback;
        }
        val retention = durationOf(text, field);
        try {
            Retention.millis(retention);
        } catch (InvalidSettingsException e) {
            throw new InvalidSettingsException(ERROR_RETENTION_OUT_OF_RANGE.formatted(field, Retention.MAX.toDays()),
                    e);
        }
        return retention;
    }

    private static Duration durationOf(String text, String field) {
        if (WITHOUT_UNIT.matcher(text).matches()) {
            throw new InvalidSettingsException(ERROR_NOT_A_DURATION.formatted(field));
        }
        try {
            return DurationStyle.detectAndParse(text);
        } catch (IllegalArgumentException e) {
            // The failure holds the text, which is not told, since a setting can hold a credential by mistake.
            throw new InvalidSettingsException(ERROR_NOT_A_DURATION.formatted(field));
        }
    }
}
