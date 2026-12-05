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
import java.time.format.DateTimeParseException;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Reads the fields of the configuration block of an attribute repository
 * strictly: a field of the wrong kind is refused, never replaced by a default.
 * Every message names the field and the PDP id.
 *
 * @since 5.0.0
 */
@UtilityClass
public class ProviderFields {

    static final String ERROR_INVALID_DURATION = "attributerepository.%s must be an ISO-8601 duration such as P7D for pdpId '%s'.";
    static final String ERROR_INVALID_NUMBER   = "attributerepository.%s must be a whole number from %d to %d for pdpId '%s'.";
    static final String ERROR_INVALID_TEXT     = "attributerepository.%s must be a text for pdpId '%s'.";
    static final String ERROR_MISSING_FIELD    = "attributerepository.%s is missing for pdpId '%s'.";

    /**
     * @param config the configuration block
     * @param key the name of the field
     * @param pdpId the PDP id the repository is built for
     * @return the text of the field, or {@code null} if the field is missing
     * @throws IllegalArgumentException if the field is not a text
     */
    public static @Nullable String text(ObjectValue config, String key, String pdpId) {
        val value = config.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof TextValue(var text)) {
            return text;
        }
        throw new IllegalArgumentException(ERROR_INVALID_TEXT.formatted(key, pdpId));
    }

    /**
     * @param config the configuration block
     * @param key the name of the field
     * @param pdpId the PDP id the repository is built for
     * @return the text of the field
     * @throws NullPointerException if the field is missing
     * @throws IllegalArgumentException if the field is not a text
     */
    public static String requiredText(ObjectValue config, String key, String pdpId) {
        return Objects.requireNonNull(text(config, key, pdpId), () -> ERROR_MISSING_FIELD.formatted(key, pdpId));
    }

    /**
     * @param config the configuration block
     * @param key the name of the field
     * @param least the least allowed number
     * @param greatest the greatest allowed number
     * @param pdpId the PDP id the repository is built for
     * @return the whole number of the field, or {@code null} if the field is
     * missing
     * @throws IllegalArgumentException if the field is not a whole number from
     * the least to the greatest
     */
    public static @Nullable Integer wholeNumber(ObjectValue config, String key, int least, int greatest, String pdpId) {
        val value = config.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof NumberValue(var number)) {
            try {
                val whole = number.intValueExact();
                if (whole >= least && whole <= greatest) {
                    return whole;
                }
            } catch (ArithmeticException e) {
                // Not a whole number of int range, refused below.
            }
        }
        throw new IllegalArgumentException(ERROR_INVALID_NUMBER.formatted(key, least, greatest, pdpId));
    }

    /**
     * @param config the configuration block
     * @param key the name of the field
     * @param least the least allowed number
     * @param greatest the greatest allowed number
     * @param pdpId the PDP id the repository is built for
     * @return the whole number of the field
     * @throws NullPointerException if the field is missing
     * @throws IllegalArgumentException if the field is not a whole number from
     * the least to the greatest
     */
    public static int requiredWholeNumber(ObjectValue config, String key, int least, int greatest, String pdpId) {
        return Objects.requireNonNull(wholeNumber(config, key, least, greatest, pdpId),
                () -> ERROR_MISSING_FIELD.formatted(key, pdpId));
    }

    /**
     * Reads a retention, written as an ISO-8601 duration such as {@code P7D}
     * or {@code PT12H}.
     *
     * @param config the configuration block
     * @param key the name of the field
     * @param fallback the retention if the field is missing
     * @param pdpId the PDP id the repository is built for
     * @return the retention
     * @throws IllegalArgumentException if the field is not such a duration, or
     * not longer than zero or longer than ten years
     */
    public static Duration retention(ObjectValue config, String key, Duration fallback, String pdpId) {
        val text = text(config, key, pdpId);
        if (text == null) {
            return fallback;
        }
        final Duration retention;
        try {
            retention = Duration.parse(text);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(ERROR_INVALID_DURATION.formatted(key, pdpId));
        }
        Retention.millis(retention);
        return retention;
    }
}
