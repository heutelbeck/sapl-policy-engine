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
package io.sapl.api.shared;

import java.util.function.Predicate;
import java.util.regex.Pattern;

import lombok.experimental.UtilityClass;

/**
 * Validates fully qualified names of attributes and functions and the names of
 * the libraries that declare them. A fully qualified name has exactly two
 * segments, {@code library.name}. Each segment uses the SAPL lexer identifier
 * characters: ASCII letters, underscores, or dollar signs, followed by those
 * characters or digits.
 */
@UtilityClass
public class NameValidator {

    static final String ERROR_INVALID_LIBRARY_NAME = """
            The name of a function library or policy information point must be a single \
            segment that starts with an ASCII letter, '_' or '$', followed by ASCII letters, \
            digits, '_' or '$'. Name was: '%s'.""";
    static final String ERROR_INVALID_NAME         = """
            The fully qualified name of an attribute or function must consist of two \
            segments separated by '.': the library name and the name of the function or \
            attribute. Each segment must start with an ASCII letter, '_' or '$', followed \
            by ASCII letters, digits, '_' or '$'. Name was: '%s'.""";
    static final String ERROR_NAME_TOO_LONG        = "The fully qualified name of an attribute or function must have at most %d characters, but has %d.";

    /**
     * The most characters of a fully qualified name. Every name is ASCII, so
     * this is also the most bytes, small enough for every database that indexes
     * names of attributes.
     */
    public static final int MAX_NAME_LENGTH = 255;

    private static final String            SEGMENT              = "[a-zA-Z_$][a-zA-Z_$0-9]*";
    private static final Predicate<String> LIBRARY_NAME_PATTERN = Pattern.compile(SEGMENT).asMatchPredicate();
    private static final Predicate<String> NAME_PATTERN         = Pattern.compile(SEGMENT + "\\." + SEGMENT)
            .asMatchPredicate();

    /**
     * @param stringUnderTest a String for validation.
     * @throws IllegalArgumentException if the stringUnderTest is not a fully
     * qualified name of two segments, {@code library.name}, or is longer than
     * {@link #MAX_NAME_LENGTH}.
     */
    public static void requireValidName(String stringUnderTest) {
        if (stringUnderTest != null && stringUnderTest.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException(
                    ERROR_NAME_TOO_LONG.formatted(MAX_NAME_LENGTH, stringUnderTest.length()));
        }
        if (stringUnderTest == null || !NAME_PATTERN.test(stringUnderTest)) {
            throw new IllegalArgumentException(ERROR_INVALID_NAME.formatted(stringUnderTest));
        }
    }

    /**
     * @param stringUnderTest the declared name of a function library or policy
     * information point.
     * @throws IllegalArgumentException if the stringUnderTest is not a single
     * identifier segment.
     */
    public static void requireValidLibraryName(String stringUnderTest) {
        if (stringUnderTest == null || !LIBRARY_NAME_PATTERN.test(stringUnderTest)) {
            throw new IllegalArgumentException(ERROR_INVALID_LIBRARY_NAME.formatted(stringUnderTest));
        }
    }
}
