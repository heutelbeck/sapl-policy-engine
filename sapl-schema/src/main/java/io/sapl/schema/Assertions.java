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

import static io.sapl.schema.Keywords.outsideVocabulary;
import static io.sapl.schema.KeywordValues.isInteger;
import static io.sapl.schema.KeywordValues.requireNumber;
import static io.sapl.schema.KeywordValues.requireString;
import static io.sapl.schema.SchemaLiterals.isNotComparable;
import static io.sapl.schema.SchemaProblem.INVALID_DIVISOR;
import static io.sapl.schema.SchemaProblem.INVALID_PATTERN;
import static io.sapl.schema.SchemaProblem.INVALID_SIZE;
import static io.sapl.schema.SchemaProblem.UNSUPPORTED_FORMAT;
import static java.util.Map.entry;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.ToIntFunction;

import com.heutelbeck.rustregex4j.IsMatch;
import com.heutelbeck.rustregex4j.Regex;
import com.heutelbeck.rustregex4j.RegexError;
import com.heutelbeck.rustregex4j.RegexErrorKind;
import com.heutelbeck.rustregex4j.RegexLimits;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Makes the assertions of a schema node.
 * <p>
 * {@link #compile} compiles the keywords that bound a number, a string or a
 * size by their name. Such a keyword says nothing about a value of another
 * kind. The other methods make the assertion of a keyword from what the
 * reader has read of it.
 */
@UtilityClass
class Assertions {
    // No Java collection or string has this size. A larger bound is lowered to it and not to the largest size,
    // so that a minimum above every possible size still fails every value.
    private static final BigDecimal FIRST_UNREPRESENTABLE_SIZE = BigDecimal.valueOf(1L + Integer.MAX_VALUE);
    // The size of a value of a kind that the keyword says nothing about.
    private static final int NO_SIZE = -1;

    @FunctionalInterface
    private interface KeywordCompiler {
        Assertion compile(Value keywordValue, Pointer pointer, RegexLimits limits);
    }

    private static final Map<String, KeywordCompiler> COMPILERS = Map.ofEntries(
            entry("minimum",
                    (value, pointer, limits) -> comparison(ValidationReason.MINIMUM, value, pointer,
                            sign -> sign >= 0)),
            entry("maximum",
                    (value, pointer, limits) -> comparison(ValidationReason.MAXIMUM, value, pointer,
                            sign -> sign <= 0)),
            entry("exclusiveMinimum",
                    (value, pointer, limits) -> comparison(ValidationReason.EXCLUSIVE_MINIMUM, value, pointer,
                            sign -> sign > 0)),
            entry("exclusiveMaximum",
                    (value, pointer, limits) -> comparison(ValidationReason.EXCLUSIVE_MAXIMUM, value, pointer,
                            sign -> sign < 0)),
            entry("multipleOf", (value, pointer, limits) -> multipleOf(value, pointer)),
            entry("pattern", Assertions::pattern), entry("format", (value, pointer, limits) -> format(value, pointer)),
            entry("minProperties",
                    (value, pointer, limits) -> atLeast(ValidationReason.MIN_PROPERTIES, value, pointer,
                            Assertions::fieldCount)),
            entry("maxProperties",
                    (value, pointer, limits) -> atMost(ValidationReason.MAX_PROPERTIES, value, pointer,
                            Assertions::fieldCount)),
            entry("minItems",
                    (value, pointer, limits) -> atLeast(ValidationReason.MIN_ITEMS, value, pointer,
                            Assertions::elementCount)),
            entry("maxItems",
                    (value, pointer, limits) -> atMost(ValidationReason.MAX_ITEMS, value, pointer,
                            Assertions::elementCount)),
            entry("minLength",
                    (value, pointer, limits) -> atLeast(ValidationReason.MIN_LENGTH, value, pointer,
                            Assertions::codePointCount)),
            entry("maxLength", (value, pointer, limits) -> atMost(ValidationReason.MAX_LENGTH, value, pointer,
                    Assertions::codePointCount)));

    /**
     * Compiles one of the keywords minimum, maximum, exclusiveMinimum,
     * exclusiveMaximum, multipleOf, pattern, format, minProperties,
     * maxProperties, minItems, maxItems, minLength and maxLength.
     *
     * @param keyword the name of the keyword
     * @param keywordValue the value written at the keyword
     * @param pointer the pointer of the keyword
     * @param limits the limits for a pattern
     * @return the assertion
     * @throws InvalidSchemaException if the value does not suit the keyword, or
     * if the keyword is none of these and so outside the vocabulary
     */
    static Assertion compile(String keyword, Value keywordValue, Pointer pointer, RegexLimits limits) {
        val compiler = COMPILERS.get(keyword);
        if (compiler == null) {
            throw outsideVocabulary(keyword, pointer);
        }
        return compiler.compile(keywordValue, pointer, limits);
    }

    /** @return the assertion of the schema false, which no value satisfies */
    static Assertion falseSchema() {
        return (value, kind, literals, remainingLevels) -> ValidationReason.FALSE_SCHEMA;
    }

    static Assertion declaredType(DeclaredType type) {
        return (value, kind, literals, remainingLevels) -> type.matchesDeclaredType(kind, value) ? null
                : ValidationReason.TYPE;
    }

    /** @param literalId the identifier of the literal of const */
    static Assertion constant(int literalId) {
        return (value, kind, literals, remainingLevels) -> {
            val valueId = literals.findLiteralId(value, remainingLevels);
            return isNotComparable(valueId) || valueId == literalId ? null : ValidationReason.CONST;
        };
    }

    /** @param literalIds the identifiers of the literals of enum */
    static Assertion enumeration(Set<Integer> literalIds) {
        return (value, kind, literals, remainingLevels) -> {
            val valueId = literals.findLiteralId(value, remainingLevels);
            return isNotComparable(valueId) || literalIds.contains(valueId) ? null : ValidationReason.ENUM;
        };
    }

    /** @param name a name that required lists */
    static Assertion requiredName(String name) {
        return (value, kind, literals, remainingLevels) -> {
            if (value instanceof ObjectValue object && !object.containsKey(name)) {
                return ValidationReason.REQUIRED;
            }
            return null;
        };
    }

    // The predicate gets the sign of the comparison of the number with the bound.
    private static Assertion comparison(ValidationReason reason, Value keywordValue, Pointer pointer,
            IntPredicate allowedSign) {
        val bound = requireNumber(keywordValue, pointer);
        return (value, kind, literals, remainingLevels) -> {
            if (value instanceof NumberValue(var number) && !allowedSign.test(number.compareTo(bound))) {
                return reason;
            }
            return null;
        };
    }

    private static Assertion multipleOf(Value keywordValue, Pointer pointer) {
        val divisor = requireNumber(keywordValue, pointer);
        if (divisor.signum() <= 0) {
            throw pointer.problem(INVALID_DIVISOR);
        }
        return (value, kind, literals, remainingLevels) -> {
            if (value instanceof NumberValue(var number) && number.remainder(divisor).signum() != 0) {
                return ValidationReason.MULTIPLE_OF;
            }
            return null;
        };
    }

    private static Assertion pattern(Value keywordValue, Pointer pointer, RegexLimits limits) {
        if (!(Regex.compile(requireString(keywordValue, pointer), limits) instanceof Regex pattern)) {
            throw pointer.problem(INVALID_PATTERN);
        }
        return (value, kind, literals, remainingLevels) -> {
            if (!(value instanceof TextValue(String text))) {
                return null;
            }
            return switch (pattern.isMatch(text)) {
            case IsMatch(var matches) -> matches ? null : ValidationReason.PATTERN;
            case RegexError error     -> reasonOf(error);
            };
        };
    }

    // Only a string that is too long exceeds a limit. Any other error means that the string could not be searched.
    private static ValidationReason reasonOf(RegexError error) {
        if (error.kind() == RegexErrorKind.TEXT_TOO_LONG) {
            return ValidationReason.REGEX_LIMIT;
        }
        return ValidationReason.REGEX_FAILURE;
    }

    private static Assertion format(Value keywordValue, Pointer pointer) {
        val format = Format.named(requireString(keywordValue, pointer));
        if (format == null) {
            throw pointer.problem(UNSUPPORTED_FORMAT);
        }
        return (value, kind, literals, remainingLevels) -> {
            if (value instanceof TextValue(String text) && !format.accepts(text)) {
                return ValidationReason.FORMAT;
            }
            return null;
        };
    }

    private static Assertion atLeast(ValidationReason reason, Value keywordValue, Pointer pointer,
            ToIntFunction<Value> size) {
        val smallest = sizeBound(keywordValue, pointer);
        return (value, kind, literals, remainingLevels) -> {
            val actual = size.applyAsInt(value);
            if (actual != NO_SIZE && actual < smallest) {
                return reason;
            }
            return null;
        };
    }

    private static Assertion atMost(ValidationReason reason, Value keywordValue, Pointer pointer,
            ToIntFunction<Value> size) {
        val largest = sizeBound(keywordValue, pointer);
        // NO_SIZE is below every bound.
        return (value, kind, literals, remainingLevels) -> {
            if (size.applyAsInt(value) > largest) {
                return reason;
            }
            return null;
        };
    }

    private static long sizeBound(Value keywordValue, Pointer pointer) {
        val count = requireNumber(keywordValue, pointer);
        if (count.signum() < 0 || !isInteger(count)) {
            throw pointer.problem(INVALID_SIZE);
        }
        return count.min(FIRST_UNREPRESENTABLE_SIZE).longValue();
    }

    private static int fieldCount(Value value) {
        if (value instanceof ObjectValue object) {
            return object.size();
        }
        return NO_SIZE;
    }

    private static int elementCount(Value value) {
        if (value instanceof ArrayValue array) {
            return array.size();
        }
        return NO_SIZE;
    }

    private static int codePointCount(Value value) {
        if (value instanceof TextValue(String text)) {
            return text.codePointCount(0, text.length());
        }
        return NO_SIZE;
    }
}
