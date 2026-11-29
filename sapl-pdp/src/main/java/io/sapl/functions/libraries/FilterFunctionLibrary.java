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

import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.val;

import java.math.BigDecimal;
import java.util.Arrays;

/**
 * Function library implementing content filtering functions for data
 * transformation in access control policies.
 * <p>
 * This library provides essential functions for redacting, replacing, and
 * removing sensitive data in authorization
 * decisions.
 */
@FunctionLibrary(name = FilterFunctionLibrary.NAME, description = FilterFunctionLibrary.DESCRIPTION, libraryDocumentation = FilterFunctionLibrary.DOCUMENTATION)
public class FilterFunctionLibrary {

    public static final String NAME          = "filter";
    public static final String DESCRIPTION   = "Functions for redacting, replacing, and removing sensitive data.";
    public static final String DOCUMENTATION = """
            # Content Filtering

            Functions for redacting, replacing, and removing sensitive data in authorization
            decisions. Use these in resource transformations to enforce data minimization.

            ## Redacting Sensitive Data

            Use `blacken` to mask portions of text while optionally revealing ends:

            ```sapl
            policy "mask credit card"
            permit
                action == "view_payment";
            transform
                resource |- {
                    @.cardNumber : filter.blacken(4, 4)
                }
            // "4111111111111111" becomes "4111XXXXXXXX1111"
            ```

            ## Removing Fields

            Use `remove` to strip fields entirely from the response:

            ```sapl
            policy "hide internal fields"
            permit
            transform
                resource |- {
                    @.internalId : filter.remove
                }
            ```

            ## Replacing Values

            Use `replace` to substitute a value while preserving error propagation:

            ```sapl
            policy "anonymize user"
            permit
            transform
                resource |- {
                    @.email : filter.replace("[redacted]")
                }
            ```

            ## Limits

            To bound memory and computation on untrusted input, the following limits apply:

            - `blacken` rejects more than 10,000 replacement repetitions, whether derived from the undisclosed code points or supplied as the optional length override.
            - `blacken` limits the repeated replacement text to 10,000,000 UTF-16 code units. Disclosed prefix and suffix text do not count toward this limit.

            These limits apply because this input may originate from the authorization subscription or from policy information points, which are not vetted to the same degree as the policies and variables shipped with the PDP configuration.
            """;

    static final String ERROR_BLACKEN_LENGTH_EXCEEDS_MAXIMUM   = "Illegal parameter for BLACKEN_LENGTH. Maximum allowed is %d.";
    static final String ERROR_BLACKEN_OUTPUT_EXCEEDS_MAXIMUM   = "Blacken output exceeds the limit. Maximum allowed output length is %d.";
    static final String ERROR_ILLEGAL_PARAMETERS_COUNT         = "Illegal number of parameters provided.";
    static final String ERROR_ILLEGAL_PARAMETER_BLACKEN_LENGTH = "Illegal parameter for BLACKEN_LENGTH. Expecting a positive integer. Got: %s.";
    static final String ERROR_ILLEGAL_PARAMETER_DISCLOSE_LEFT  = "Illegal parameter for DISCLOSE_LEFT. Expecting a positive integer. Got: %s.";
    static final String ERROR_ILLEGAL_PARAMETER_DISCLOSE_RIGHT = "Illegal parameter for DISCLOSE_RIGHT. Expecting a positive integer. Got: %s.";
    static final String ERROR_ILLEGAL_PARAMETER_REPLACEMENT    = "Illegal parameter for REPLACEMENT. Expecting a string. Got: %s.";
    static final String ERROR_ILLEGAL_PARAMETER_STRING         = "Illegal parameter for STRING. Expecting a string. Got: %s.";

    private static final int        ORIGINAL_STRING_INDEX                    = 0;
    private static final int        DISCLOSE_LEFT_INDEX                      = 1;
    private static final int        DISCLOSE_RIGHT_INDEX                     = 2;
    private static final int        REPLACEMENT_INDEX                        = 3;
    private static final int        BLACKEN_LENGTH_INDEX                     = 4;
    static final int                MAX_BLACKEN_LENGTH                       = 10_000;
    private static final long       MAX_BLACKEN_OUTPUT_LENGTH                = 10_000_000L;
    private static final int        MAXIMAL_NUMBER_OF_PARAMETERS_FOR_BLACKEN = 5;
    private static final BigDecimal MAX_DISCLOSED_CODE_POINTS                = BigDecimal
            .valueOf(Integer.MAX_VALUE / 2);

    private static final int    CALCULATED_BLACKEN_LENGTH                  = -1;
    private static final int    DEFAULT_NUMBER_OF_CHARACTERS_TO_SHOW_LEFT  = 0;
    private static final int    DEFAULT_NUMBER_OF_CHARACTERS_TO_SHOW_RIGHT = 0;
    private static final String DEFAULT_REPLACEMENT                        = "X";

    /**
     * Replaces a section of a text with a replacement string, using Unicode code point positions.
     *
     * @param parameters
     * STRING (original textual Value), DISCLOSE_LEFT leave this number of
     * code points original on the left
     * side of the string, DISCLOSE_RIGHT leave this number of characters original
     * on the right side of the
     * string, REPLACEMENT the replacement characters, defaulting to X,
     * BLACKEN_LENGTH the number of
     * replacement characters to use, overriding the calculated length.
     *
     * @return the original Text value with the indicated characters replaced with
     * the replacement characters.
     */
    @Function(docs = """
            Blacken text by replacing Unicode code points with a replacement string.

            Disclosure counts and the automatically calculated replacement count use Unicode code
            points. Combining marks count separately. The optional width overrides the number of
            replacement repetitions. Overlapping disclosed ends leave the original text unchanged.
            """)
    public static Value blacken(Value... parameters) {
        if (parameters.length > MAXIMAL_NUMBER_OF_PARAMETERS_FOR_BLACKEN) {
            return Value.error(ERROR_ILLEGAL_PARAMETERS_COUNT);
        }
        if (parameters.length == 0 || !(parameters[ORIGINAL_STRING_INDEX] instanceof TextValue(String original))) {
            return Value.error(ERROR_ILLEGAL_PARAMETER_STRING, Arrays.toString(parameters));
        }
        var replacement = DEFAULT_REPLACEMENT;
        if (parameters.length > REPLACEMENT_INDEX) {
            if (!(parameters[REPLACEMENT_INDEX] instanceof TextValue(String text))) {
                return Value.error(ERROR_ILLEGAL_PARAMETER_REPLACEMENT, parameters[REPLACEMENT_INDEX]);
            }
            replacement = text;
        }
        val discloseRight = nonNegativeInteger(parameters, DISCLOSE_RIGHT_INDEX,
                DEFAULT_NUMBER_OF_CHARACTERS_TO_SHOW_RIGHT);
        if (discloseRight == null) {
            return Value.error(ERROR_ILLEGAL_PARAMETER_DISCLOSE_RIGHT, parameters[DISCLOSE_RIGHT_INDEX]);
        }
        val discloseLeft = nonNegativeInteger(parameters, DISCLOSE_LEFT_INDEX,
                DEFAULT_NUMBER_OF_CHARACTERS_TO_SHOW_LEFT);
        if (discloseLeft == null) {
            return Value.error(ERROR_ILLEGAL_PARAMETER_DISCLOSE_LEFT, parameters[DISCLOSE_LEFT_INDEX]);
        }
        val blackenLength = nonNegativeInteger(parameters, BLACKEN_LENGTH_INDEX, CALCULATED_BLACKEN_LENGTH);
        if (blackenLength == null) {
            return Value.error(ERROR_ILLEGAL_PARAMETER_BLACKEN_LENGTH, parameters[BLACKEN_LENGTH_INDEX]);
        }
        if (blackenLength > MAX_BLACKEN_LENGTH) {
            return Value.error(ERROR_BLACKEN_LENGTH_EXCEEDS_MAXIMUM, MAX_BLACKEN_LENGTH);
        }
        return blacken(original, replacement, discloseRight, discloseLeft, blackenLength);
    }

    private static Value blacken(String original, String replacement, int discloseRight, int discloseLeft,
            int blackenLength) {
        val length = original.codePointCount(0, original.length());
        if (discloseLeft + discloseRight >= length) {
            return Value.of(original);
        }
        val replacedChars = length - discloseLeft - discloseRight;
        var repetitions   = replacedChars;
        if (blackenLength != CALCULATED_BLACKEN_LENGTH) {
            repetitions = blackenLength;
        }
        if (repetitions > MAX_BLACKEN_LENGTH) {
            return Value.error(ERROR_BLACKEN_LENGTH_EXCEEDS_MAXIMUM, MAX_BLACKEN_LENGTH);
        }
        if ((long) replacement.length() * repetitions > MAX_BLACKEN_OUTPUT_LENGTH) {
            return Value.error(ERROR_BLACKEN_OUTPUT_EXCEEDS_MAXIMUM, MAX_BLACKEN_OUTPUT_LENGTH);
        }
        val leftEnd    = original.offsetByCodePoints(0, discloseLeft);
        val rightStart = original.offsetByCodePoints(0, discloseLeft + replacedChars);
        return Value
                .of(original.substring(0, leftEnd) + replacement.repeat(repetitions) + original.substring(rightStart));
    }

    // Absent parameters yield the default. A null result marks a parameter that is
    // not a non-negative integer.
    private static Integer nonNegativeInteger(Value[] parameters, int index, int defaultValue) {
        if (parameters.length <= index) {
            return defaultValue;
        }
        if (parameters[index] instanceof NumberValue(BigDecimal value) && value.signum() >= 0
                && value.stripTrailingZeros().scale() <= 0) {
            return value.min(MAX_DISCLOSED_CODE_POINTS).intValue();
        }
        return null;
    }

    /**
     * Replaces the original with another value.
     *
     * @param original
     * the original value, which is ignored unless it's an error.
     * @param replacement
     * a replacement value.
     *
     * @return the replacement value, or the original if it's an error.
     */
    @Function(docs = "Replace a value with another value (error bubbles up)")
    public static Value replace(Value original, Value replacement) {
        if (original instanceof ErrorValue) {
            return original;
        }
        return replacement;
    }

    /**
     * Replaces any value with UNDEFINED.
     *
     * @param original
     * some value
     *
     * @return Value.UNDEFINED
     */
    @Function(docs = "Remove a value by replacing it with undefined")
    public static Value remove(Value original) {
        return Value.UNDEFINED;
    }
}
