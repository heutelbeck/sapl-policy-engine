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

import com.heutelbeck.rustregex4j.RegexError;
import com.heutelbeck.rustregex4j.RegexErrorKind;
import io.sapl.api.model.*;
import io.sapl.compiler.util.LinearRegex;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("PatternsFunctionLibrary")
class PatternsFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new PatternsFunctionLibrary())).doesNotThrowAnyException();
    }

    @Test
    @Timeout(15)
    @DisplayName("a regex that backtracking engines take exponential time for finds no match in linear time")
    void whenPatternWouldBacktrackCatastrophicallyThenFindMatchesAnswersQuickly() {
        val pattern = (TextValue) Value.of("(.*,){30}P");
        val value   = (TextValue) Value.of("1,".repeat(30_000));
        val result  = PatternsFunctionLibrary.findMatches(pattern, value);
        assertThat(result).isEqualTo(Value.EMPTY_ARRAY);
    }

    private static String reason(RegexErrorKind kind) {
        return LinearRegex.describe(new RegexError(kind, ""));
    }

    private static ArrayValue createDelimitersArray(String... delimiters) {
        if (delimiters.length == 0) {
            return ArrayValue.builder().build();
        }
        val builder = ArrayValue.builder();
        for (val delimiter : delimiters) {
            builder.add(Value.of(delimiter));
        }
        return builder.build();
    }

    private static void assertError(String pattern, String value, String expectedMessage, String... delimiters) {
        val delimitersArray = createDelimitersArray(delimiters);
        val result          = PatternsFunctionLibrary.matchGlob((TextValue) Value.of(pattern),
                (TextValue) Value.of(value), (ArrayValue) delimitersArray);
        assertThat(result).isEqualTo(Value.error(expectedMessage));
    }

    @Test
    void whenTemplateHasEmptyDelimitersThenReturnsError() {
        val result1 = PatternsFunctionLibrary.matchTemplate(Value.of("test{{pattern}}"), Value.of("test123"),
                Value.of(""), Value.of("}}"));
        assertThat(result1).isEqualTo(Value.error(PatternsFunctionLibrary.ERROR_DELIMITERS_EMPTY));

        val result2 = PatternsFunctionLibrary.matchTemplate(Value.of("test{{pattern}}"), Value.of("test123"),
                Value.of("{{"), Value.of(""));
        assertThat(result2).isEqualTo(Value.error(PatternsFunctionLibrary.ERROR_DELIMITERS_EMPTY));
    }

    @Test
    void whenTemplateHasUnclosedDelimitersThenReturnsError() {
        val error = PatternsFunctionLibrary.matchTemplate(Value.of("test{pattern"), Value.of("test123"), Value.of("{"),
                Value.of("}"));
        assertThat(error).isEqualTo(Value.error(PatternsFunctionLibrary.ERROR_TEMPLATE_FORMAT));
    }

    @Test
    void whenPatternTooLongThenRejected() {
        val longPattern = "*".repeat(PatternsFunctionLibrary.MAX_PATTERN_LENGTH + 1);
        assertError(longPattern, "test",
                PatternsFunctionLibrary.ERROR_PATTERN_TOO_LONG.formatted(PatternsFunctionLibrary.MAX_PATTERN_LENGTH));
    }

    @Test
    void whenInputTooLongThenRejected() {
        val longValue = "a".repeat(PatternsFunctionLibrary.MAX_INPUT_LENGTH + 1);
        assertError("*", longValue,
                PatternsFunctionLibrary.ERROR_INPUT_TOO_LONG.formatted(PatternsFunctionLibrary.MAX_INPUT_LENGTH));
    }

    @ParameterizedTest(name = "{0}")
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    @ValueSource(strings = { "(a+)+", "(a*)*", "(a|a)*", "(a|ab)*", "(.*)*", "(a+)+b", ".*.*test" })
    @DisplayName("nested quantifiers that backtracking engines take exponential time for are matched in linear time")
    void whenNestedQuantifiersOnHostileInputThenMatchedInLinearTime(String pattern) {
        val result = PatternsFunctionLibrary.findMatchesLimited(Value.of(pattern), Value.of("a".repeat(59_999) + "X"),
                Value.of(1));
        assertThat(result).isInstanceOf(ArrayValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            a look-ahead                        | a(?=b)
            a negative look-ahead               | a(?!b)
            a look-behind                       | (?<=a)b
            a backreference                     | (a)\\1
            an atomic group                     | (?>a)
            a repetition without an argument    | {5,10}{5,10}
            a quoted section of Java            | \\Qa.b\\E
            a program that is too large         | (?:a{1000}){1000}
            """)
    @DisplayName("a construct that needs backtracking or a too large program makes a regex invalid")
    void whenRegexNeedsBacktrackingOrIsTooLargeThenInvalid(String description, String pattern) {
        val refusal = LinearRegex.compile(pattern);
        val result  = PatternsFunctionLibrary.findMatches(Value.of(pattern), Value.of("aab"));
        assertThat(refusal).isInstanceOfSatisfying(RegexError.class, error -> assertThat(result).isEqualTo(Value
                .error(PatternsFunctionLibrary.ERROR_INVALID_REGEX.formatted(pattern, LinearRegex.describe(error)))));
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void whenComplexGlobPatternsThenCompletesQuickly() {
        val complexPattern = "{a,b,c,d,e,f,g,h,i,j,k,l,m,n,o,p}*{1,2,3,4,5}";
        val result         = PatternsFunctionLibrary.matchGlob((TextValue) Value.of(complexPattern),
                (TextValue) Value.of("test"), ArrayValue.builder().build());
        assertThat(result).isInstanceOf(BooleanValue.class);

        val deeplyNested = "{".repeat(100) + "a" + "}".repeat(100);
        val nestedResult = PatternsFunctionLibrary.matchGlob((TextValue) Value.of(deeplyNested),
                (TextValue) Value.of("a"), ArrayValue.builder().build());
        assertThat(nestedResult instanceof BooleanValue || nestedResult instanceof ErrorValue).isTrue();
    }

    @Test
    void whenPatternCacheUsedThenImprovesPerformance() {
        val pattern = "[a-z]+@[a-z]+\\.com";
        val value1  = "alice@example.com";
        val value2  = "bob@test.com";

        val startTime = System.nanoTime();
        for (int i = 0; i < 1000; i++) {
            PatternsFunctionLibrary.findMatches((TextValue) Value.of(pattern), (TextValue) Value.of(value1));
            PatternsFunctionLibrary.findMatches((TextValue) Value.of(pattern), (TextValue) Value.of(value2));
        }
        val cachedTime = System.nanoTime() - startTime;

        assertThat(cachedTime).isLessThan(TimeUnit.SECONDS.toNanos(1));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(ints = { -1, -100 })
    void whenNegativeLimitsThenRejected(int limit) {
        val result = PatternsFunctionLibrary.findMatchesLimited((TextValue) Value.of("\\d+"),
                (TextValue) Value.of("123"), (NumberValue) Value.of(limit));
        assertThat(result).isEqualTo(Value.error(PatternsFunctionLibrary.ERROR_LIMIT_NEGATIVE));
    }

    @Test
    void whenErrorOccursThenMessageIncludesPositionInformation() {
        val result = PatternsFunctionLibrary.matchGlob((TextValue) Value.of("test[unclosed"),
                (TextValue) Value.of("test"), ArrayValue.builder().build());

        assertThat(result).isEqualTo(Value.error(PatternsFunctionLibrary.ERROR_UNCLOSED_CHAR_CLASS.formatted(4)));
    }

    @Test
    @DisplayName("a replacement whose result exceeds the text limit is an error")
    void whenReplaceAllOutputExceedsMaximumThenError() {
        val value       = Value.of("a".repeat(60_000));
        val replacement = Value.of("X".repeat(200));
        val result      = PatternsFunctionLibrary.replaceAll(value, Value.of("a"), replacement);

        assertThat(result).isEqualTo(Value.error(
                PatternsFunctionLibrary.ERROR_SEARCH_FAILED.formatted("a", reason(RegexErrorKind.RESULT_TOO_LONG))));
    }

    @Test
    @DisplayName("a replacement longer than the text limit is an error")
    void whenReplacementExceedsTextLimitThenErrorValue() {
        val value       = Value.of("a" + "b".repeat(59_999));
        val replacement = Value.of("X".repeat(LinearRegex.DEFAULT_MAX_TEXT_BYTES + 1));
        val result      = PatternsFunctionLibrary.replaceAll(value, Value.of("a"), replacement);

        assertThat(result).isEqualTo(Value.error(
                PatternsFunctionLibrary.ERROR_SEARCH_FAILED.formatted("a", reason(RegexErrorKind.TEXT_TOO_LONG))));
    }

    @Test
    @DisplayName("a text within the length check but beyond the text limit in UTF-8 is an error of the search")
    void whenTextExceedsTextLimitOnlyInBytesThenSearchFails() {
        val value  = Value.of("\u00e9".repeat(PatternsFunctionLibrary.MAX_INPUT_LENGTH / 2 + 1));
        val result = PatternsFunctionLibrary.findMatches(Value.of("a"), value);

        assertThat(result).isEqualTo(Value.error(
                PatternsFunctionLibrary.ERROR_SEARCH_FAILED.formatted("a", reason(RegexErrorKind.TEXT_TOO_LONG))));
    }

}
