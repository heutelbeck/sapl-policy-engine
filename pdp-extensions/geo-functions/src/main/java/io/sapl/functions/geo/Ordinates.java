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
package io.sapl.functions.geo;

import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Reads the numbers of positions in text formats.
 */
@UtilityClass
class Ordinates {

    private static final Pattern NUMBER     = Pattern
            .compile("[+-]?(?:[0-9]++(?:\\.[0-9]*+)?|\\.[0-9]++)(?:[eE][+-]?[0-9]++)?");
    private static final Pattern WHITESPACE = Pattern.compile("[ \\t\\r\\n]++");

    /**
     * @param text words separated by white space
     * @return the words
     */
    static String[] words(String text) {
        return Arrays.stream(WHITESPACE.split(text)).filter(word -> !word.isEmpty()).toArray(String[]::new);
    }

    static String withoutWhitespaceAroundCommas(String text) {
        return Arrays.stream(text.split(",", -1)).map(String::trim).collect(Collectors.joining(","));
    }

    /**
     * @param numbers decimal numbers, with an exponent if need be
     * @return their values, or {@code null} if one is no number
     */
    static double[] numbers(String... numbers) {
        val trimmed = Arrays.stream(numbers).map(String::trim).toList();
        if (!trimmed.stream().allMatch(number -> NUMBER.matcher(number).matches())) {
            return null;
        }
        return trimmed.stream().mapToDouble(Double::parseDouble).toArray();
    }
}
