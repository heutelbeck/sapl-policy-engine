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
import io.sapl.api.functions.FunctionInvocation;
import io.sapl.compiler.util.LinearRegex;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("PatternsFunctionLibrary")
class PatternsFunctionLibraryTests {

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = { "escaped a | [a\\-c] | a | true", "escaped hyphen | [a\\-c] | - | true",
            "escaped c | [a\\-c] | c | true", "escaped excludes range | [a\\-c] | b | false",
            "class a | {[a,b],x} | a | true", "class comma | {[a,b],x} | , | true", "class b | {[a,b],x} | b | true",
            "class alternative | {[a,b],x} | x | true", "class excludes c | {[a,b],x} | c | false",
            "class closing brace | {[}],x} | } | true", "brace alternative | {[}],x} | x | true",
            "brace excludes a | {[}],x} | a | false" })
    void whenCharacterClassesContainEscapedHyphensOrAlternativePunctuationThenMatchTheirCharacters(String name,
            String pattern, String text, boolean expected) {
        val broker = new DefaultFunctionBroker();
        broker.load(new PatternsFunctionLibrary());
        val invocation = new FunctionInvocation("patterns.matchGlobWithoutDelimiters",
                List.of(Value.of(pattern), Value.of(text)));
        assertThat(broker.evaluateFunction(invocation)).isEqualTo(Value.of(expected));
    }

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

    private static void assertMatch(String pattern, String value, boolean expected, String... delimiters) {
        val delimitersArray = createDelimitersArray(delimiters);
        val result          = PatternsFunctionLibrary.matchGlob((TextValue) Value.of(pattern),
                (TextValue) Value.of(value), delimitersArray);
        assertThat(result).isInstanceOf(BooleanValue.class).isEqualTo(Value.of(expected));
    }

    private static void assertMatchWithoutDelimiters(String pattern, String value) {
        val result = PatternsFunctionLibrary.matchGlobWithoutDelimiters((TextValue) Value.of(pattern),
                (TextValue) Value.of(value));
        assertThat(result).isInstanceOf(BooleanValue.class).isEqualTo(Value.TRUE);
    }

    private static void assertError(String pattern, String value, String expectedMessage, String... delimiters) {
        val delimitersArray = createDelimitersArray(delimiters);
        val result          = PatternsFunctionLibrary.matchGlob((TextValue) Value.of(pattern),
                (TextValue) Value.of(value), (ArrayValue) delimitersArray);
        assertThat(result).isEqualTo(Value.error(expectedMessage));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @CsvSource({ "*.github.com, api.github.com, true", "*.github.com, api.cdn.github.com, false",
            "**.github.com, api.cdn.github.com, true", "api.*.com, api.github.com, true",
            "api.*.*.com, api.cdn.github.com, true", "*, anything, true", "*, with.dot, false", "**, with.dot, true",
            "'', '', true", "'', anything, false" })
    void whenMatchingGlobWithDefaultDelimiterThenMatchesAsExpected(String pattern, String value, boolean expected) {
        assertMatch(pattern, value, expected);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = { "user:*:read | user:admin:read | true",
            "user:*:read | user:admin:data:read | false", "user:**:read | user:admin:data:read | true",
            "a*c | abc | true", "a*c | a.b:c | false" })
    void whenMatchingGlobWithCustomDelimitersThenMatchesAsExpected(String pattern, String value, boolean expected) {
        assertMatch(pattern, value, expected, ":");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "c?t, cat, true", "c?t, ct, false", "c?t, coat, false", "file-[0-9]??.txt, file-5xy.txt, true",
            "a?c, abc, true" })
    void whenUsingSingleCharacterWildcardThenMatchesExactlyOneCharacter(String pattern, String value,
            boolean expected) {
        assertMatch(pattern, value, expected);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "[abc]at, bat, true", "[abc]at, lat, false", "[!abc]at, lat, true", "[!abc]at, bat, false",
            "[a-c]at, bat, true", "[a-c]at, lat, false", "[!a-c]at, lat, true", "[0-9]*.txt, 5file.txt, true",
            "[0-9]*.txt, file.txt, false", "[!0-9]*.txt, file.txt, true" })
    void whenUsingCharacterClassesThenMatchesCorrectly(String pattern, String value, boolean expected) {
        assertMatch(pattern, value, expected);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "'{cat,bat,[fr]at}', cat, true", "'{cat,bat,[fr]at}', rat, true", "'{cat,bat,[fr]at}', mat, false",
            "'*.{jpg,png,gif}', photo.jpg, true", "'*.{jpg,png,gif}', file.txt, false", "'{a,{b,c}}', b, true",
            "'{test}', test, true", "'{*.jpg,*.png}', photo.jpg, true" })
    void whenUsingAlternativesThenMatchesAnyOption(String pattern, String value, boolean expected) {
        assertMatch(pattern, value, expected);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "'file\\*.txt', 'file*.txt', true", "'file\\*.txt', file123.txt, false",
            "'test\\?mark', 'test?mark', true", "'data\\[1\\]', 'data[1]', true", "'\\d+', 'd+', true",
            "'\\w*', w, true" })
    void whenEscapingSpecialCharactersThenMatchesLiterally(String pattern, String value, boolean expected) {
        assertMatch(pattern, value, expected);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "'[\\*]', '*', true", "'[\\?]', '?', true", "'[\\[]', '[', true", "'[\\]]', ']', true",
            "'[-abc]', '-', true", "'[abc-]', '-', true" })
    void whenEscapingMetacharactersInCharacterClassThenMatchesLiterally(String pattern, String value,
            boolean expected) {
        assertMatch(pattern, value, expected);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "*hub.com, api.cdn.github.com", "*.github.com, api.github.com",
            "user:*:read, user:admin:data:extra:read", "file-[0-9]??.txt, file-5xy.txt", "[0-9]*, 123",
            "'{*.jpg,*.png}', photo.jpg" })
    void whenMatchingGlobWithoutDelimitersThenAllowsCrossingBoundaries(String pattern, String value) {
        assertMatchWithoutDelimiters(pattern, value);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "café*, café-file.txt", "日本*, 日本語.txt", "🎉*, 🎉party.txt", "*é*, café" })
    void whenUsingUnicodeCharactersThenHandledCorrectly(String pattern, String value) {
        assertMatchWithoutDelimiters(pattern, value);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = { "\u0000", "\n", "\r", "\t", "\u0001", "\u001F" })
    void whenUsingControlCharactersThenDoesNotBypassValidation(String controlChar) {
        val pattern = "test" + controlChar + "pattern";
        val result  = PatternsFunctionLibrary.matchGlob((TextValue) Value.of(pattern), (TextValue) Value.of(pattern),
                ArrayValue.builder().build());
        assertThat(result).withFailMessage("Control character should not cause errors: %s", controlChar)
                .isInstanceOf(BooleanValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "., a.b.c, false", "$, a$b$c, false", "^, a^b^c, false", "(, a(b)c, false", "[, a[b]c, false" })
    void whenDelimiterHasRegexSpecialCharactersThenEscapedProperly(String delimiter, String value, boolean expected) {
        assertMatch("a*c", value, expected, delimiter);
        assertMatch("a**c", value, true, delimiter);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @CsvSource({ "'', a.b.c, true", "::, a::b::c, false" })
    void whenUsingEmptyOrMultiCharDelimitersThenHandledCorrectly(String delimiter, String value, boolean expected) {
        assertMatch("a*c", value, expected, delimiter);
        if (!delimiter.isEmpty()) {
            assertMatch("a**c", value, true, delimiter);
        }
    }

    @Test
    void whenUsingMultipleDelimitersInGlobThenAllRespected() {
        assertMatch("a*c", "a.b:c", false, ".", ":");
        assertMatch("a**c", "a.b:c", true, ".", ":");
    }

    @Test
    void whenEmptyDelimitersArrayThenUsesDefault() {
        val emptyArray = ArrayValue.builder().build();
        val result     = PatternsFunctionLibrary.matchGlob((TextValue) Value.of("*.com"),
                (TextValue) Value.of("example.com"), emptyArray);
        assertThat(result).isInstanceOf(BooleanValue.class).isEqualTo(Value.TRUE);
    }

    @Test
    void whenUndefinedDelimitersThenUsesDefault() {
        val result = PatternsFunctionLibrary.matchGlob((TextValue) Value.of("*.com"),
                (TextValue) Value.of("example.com"), ArrayValue.builder().build());
        assertThat(result).isInstanceOf(BooleanValue.class).isEqualTo(Value.TRUE);
    }

    @Test
    void whenEmptyPatternThenMatchesOnlyEmptyValue() {
        assertMatch("", "", true);
        assertMatch("", "anything", false);
    }

    @Test
    void whenSingleWildcardThenMatchesEmptyString() {
        assertMatch("*", "", true);
        assertMatch("file*", "file", true);
        assertMatch("*file", "file", true);
    }

    @Test
    void whenWildcardEncountersDelimiterThenDoesNotCross() {
        assertMatch("*", "a.b", false, ".");
        assertMatch("*.*", "a.b", true, ".");
        assertMatch("*.*.*", "a.b.c", true, ".");
    }

    @Test
    void whenDoubleWildcardThenCrossesDelimiters() {
        assertMatch("**", "a.b.c", true, ".");
        assertMatch("a**c", "a.b.c", true, ".");
        assertMatch("a**b**c", "a.x.b.y.c", true, ".");
    }

    @Test
    void whenDashInCharacterClassThenHandledCorrectly() {
        assertMatch("[-abc]", "-", true);
        assertMatch("[-abc]", "a", true);
        assertMatch("[abc-]", "-", true);
        assertMatch("[a-c]", "b", true);
        assertMatch("[a-c]", "-", false);
    }

    @Test
    void whenEmptyAlternativesThenMatchEmptyString() {
        assertMatch("{}", "", true);
        assertMatch("{,}", "", true);
        assertMatch("{,,}", "", true);
    }

    @Test
    void whenAlternativesWithComplexPatternsThenAllEvaluated() {
        assertMatch("{[a-z]*,[0-9]*,test?.txt}", "abc", true);
        assertMatch("{[a-z]*,[0-9]*,test?.txt}", "123", true);
        assertMatch("{[a-z]*,[0-9]*,test?.txt}", "testX.txt", true);
        assertMatch("{*.jpg,test[0-9]??.txt,data\\*.csv}", "photo.jpg", true);
        assertMatch("{*.jpg,test[0-9]??.txt,data\\*.csv}", "test5ab.txt", true);
        assertMatch("{*.jpg,test[0-9]??.txt,data\\*.csv}", "data*.csv", true);
    }

    @Test
    void whenEscapeAtEndOfPatternThenMatchesBackslash() {
        assertMatch("test\\", "test\\", true);
    }

    @Test
    void whenValidatingRegexThenChecksPatternSyntax() {
        val validPattern   = PatternsFunctionLibrary.isValidRegex(Value.of("[a-z]+"));
        val invalidPattern = PatternsFunctionLibrary.isValidRegex(Value.of("[a-z"));
        val tooLong        = PatternsFunctionLibrary
                .isValidRegex(Value.of("a".repeat(PatternsFunctionLibrary.MAX_PATTERN_LENGTH + 1)));
        val tooLarge       = PatternsFunctionLibrary.isValidRegex(Value.of("(?:a{1000}){1000}"));

        assertThat(validPattern).isEqualTo(Value.TRUE);
        assertThat(invalidPattern).isEqualTo(Value.FALSE);
        assertThat(tooLong).isEqualTo(Value.FALSE);
        assertThat(tooLarge).isEqualTo(Value.FALSE);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "(a+)+", "(a*)*", ".*.*test", "(a|ab)*", "[a-z]+", "[a-z", "(?=a)b", "(a)\\1",
            "(?:a{1000}){1000}" })
    @DisplayName("isValidRegex accepts exactly the patterns that findMatches can use")
    void whenValidatingRegexThenVerdictAgreesWithFindMatches(String pattern) {
        val valid  = PatternsFunctionLibrary.isValidRegex(Value.of(pattern));
        val usable = !(PatternsFunctionLibrary.findMatches(Value.of(pattern),
                Value.of("aaa test")) instanceof ErrorValue);
        assertThat(valid).isEqualTo(Value.of(usable));
    }

    @Test
    void whenFindMatchesThenExtractsAllMatches() {
        val result = PatternsFunctionLibrary.findMatches(Value.of("\\d+"), Value.of("abc 123 def 456 ghi 789"));
        assertThat(result).isInstanceOf(ArrayValue.class);
        val array = (ArrayValue) result;
        assertThat(array).hasSize(3).extracting(value -> ((TextValue) value).value()).containsExactly("123", "456",
                "789");
    }

    @Test
    void whenFindMatchesLimitedThenRespectsLimit() {
        val result = PatternsFunctionLibrary.findMatchesLimited(Value.of("\\d+"), Value.of("123 456 789"), Value.of(2));
        assertThat(result).isInstanceOf(ArrayValue.class)
                .satisfies(actual -> assertThat((ArrayValue) actual).hasSize(2));
    }

    @Test
    void whenFindAllSubmatchThenExtractsGroups() {
        val result = PatternsFunctionLibrary.findAllSubmatch(Value.of("(\\d+)-(\\d+)"), Value.of("123-456 789-012"));
        assertThat(result).isInstanceOf(ArrayValue.class);
        val array       = (ArrayValue) result;
        val firstMatch  = (ArrayValue) array.get(0);
        val secondMatch = (ArrayValue) array.get(1);

        assertThat(firstMatch).satisfies(actual -> assertThat(actual.get(0)).isEqualTo(Value.of("123-456")),
                actual -> assertThat(actual.get(1)).isEqualTo(Value.of("123")),
                actual -> assertThat(actual.get(2)).isEqualTo(Value.of("456")));
        assertThat(secondMatch).satisfies(actual -> assertThat(actual.get(1)).isEqualTo(Value.of("789")),
                actual -> assertThat(actual.get(2)).isEqualTo(Value.of("012")));
    }

    @Test
    void whenFindAllSubmatchWithNullGroupsThenHandledCorrectly() {
        val result = PatternsFunctionLibrary.findAllSubmatch(Value.of("(a)?(b)"), Value.of("b ab"));
        assertThat(result).isInstanceOf(ArrayValue.class);
        val array  = (ArrayValue) result;
        val first  = (ArrayValue) array.get(0);
        val second = (ArrayValue) array.get(1);

        assertThat(first.get(1)).isInstanceOf(NullValue.class);
        assertThat(second.get(1)).isEqualTo(Value.of("a"));
    }

    @Test
    void whenReplaceAllThenSubstitutesMatches() {
        val result = PatternsFunctionLibrary.replaceAll(Value.of("123 456 789"), Value.of("\\d+"), Value.of("X"));
        assertThat(result).isInstanceOf(TextValue.class).isEqualTo(Value.of("X X X"));
    }

    @Test
    void whenReplaceAllWithBackreferencesThenSupportsGroupReferences() {
        val result = PatternsFunctionLibrary.replaceAll(Value.of("John Doe"), Value.of("(\\w+) (\\w+)"),
                Value.of("$2, $1"));
        assertThat(result).isInstanceOf(TextValue.class).isEqualTo(Value.of("Doe, John"));
    }

    @Test
    void whenSplitThenDividesTextByPattern() {
        val result = PatternsFunctionLibrary.split(Value.of(","), Value.of("a,b,c,d"));
        assertThat(result).isInstanceOf(ArrayValue.class);
        val array = (ArrayValue) result;
        assertThat(array).hasSize(4).extracting(value -> ((TextValue) value).value()).containsExactly("a", "b", "c",
                "d");
    }

    @Test
    void whenSplitWithComplexPatternThenHandlesCorrectly() {
        val result = PatternsFunctionLibrary.split(Value.of("\\s+"), Value.of("word1  word2    word3"));
        assertThat(result).isInstanceOf(ArrayValue.class);
        val array = (ArrayValue) result;
        assertThat(array).hasSize(3).extracting(value -> ((TextValue) value).value()).containsExactly("word1", "word2",
                "word3");
    }

    @Test
    void whenEscapeGlobThenEscapesMetacharacters() {
        val result = PatternsFunctionLibrary.escapeGlob(Value.of("file*.txt"));
        assertThat(result).isInstanceOf(TextValue.class).isEqualTo(Value.of("file\\*.txt"));
        assertMatch(((TextValue) result).value(), "file*.txt", true);
    }

    @Test
    void whenMatchTemplateWithLiteralAndPatternsThenMatchesCorrectly() {
        val result = PatternsFunctionLibrary.matchTemplate(Value.of("user-{{\\d+}}-file"), Value.of("user-123-file"),
                Value.of("{{"), Value.of("}}"));
        assertThat(result).isInstanceOf(BooleanValue.class).isEqualTo(Value.TRUE);
    }

    @Test
    void whenMatchTemplateWithEscapedLiteralsThenHandlesCorrectly() {
        val result = PatternsFunctionLibrary.matchTemplate(Value.of("file\\*{{\\d+}}"), Value.of("file*42"),
                Value.of("{{"), Value.of("}}"));
        assertThat(result).isInstanceOf(BooleanValue.class).isEqualTo(Value.TRUE);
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

    @Test
    void whenRegexInputTooLongThenRejected() {
        val longRegex   = "a".repeat(PatternsFunctionLibrary.MAX_PATTERN_LENGTH + 1);
        val regexResult = PatternsFunctionLibrary.findMatches(Value.of(longRegex), Value.of("test"));
        assertThat(regexResult).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "(a+)+", "(a*)*", "(a|a)*", "(a|ab)*", "(.*)*", "(a+)+b", ".*.*test" })
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    @DisplayName("nested quantifiers that backtracking engines take exponential time for are matched in linear time")
    void whenNestedQuantifiersOnHostileInputThenMatchedInLinearTime(String pattern) {
        val result = PatternsFunctionLibrary.findMatchesLimited(Value.of(pattern), Value.of("a".repeat(59_999) + "X"),
                Value.of(1));
        assertThat(result).isInstanceOf(ArrayValue.class);
    }

    @Test
    @DisplayName("a pattern with many alternatives is matched")
    void whenManyAlternationsThenMatched() {
        val manyAlternations = "(" + "a|".repeat(101) + "b)";
        val result           = PatternsFunctionLibrary.findMatches(Value.of(manyAlternations), Value.of("tbt"));
        assertThat(result).isEqualTo(Value.ofArray(Value.of("b")));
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

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            an ampersand pair is literal                 | [a&&b]  | &     | true
            an ampersand pair excludes other characters  | [a&&b]  | x     | false
            a tilde pair is literal                      | [~~]    | ~     | true
            """)
    @DisplayName("a glob class holds the characters written in it, never a set operation of the regex syntax")
    void whenGlobClassHoldsSetOperatorsThenTheyAreLiterals(String description, String glob, String text,
            boolean expected) {
        assertThat(PatternsFunctionLibrary.matchGlobWithoutDelimiters(Value.of(glob), Value.of(text)))
                .isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            a numbered group                    | (a)(b)     | ab   | $2$1       | ba
            a named group                       | (?<x>a)b   | ab   | ${x}${x}   | aa
            a group that did not participate    | (a)?b      | b    | [$1]       | []
            a doubled dollar                    | a          | a    | $$1        | $1
            a backslash stands for itself       | (a)        | a    | \\$1       | \\a
            braces end a group number           | (a)        | a    | ${1}0      | a0
            a name takes all following digits   | (a)        | a    | <$10>      | <>
            a group the pattern does not have   | (a)        | a    | <$2>       | <>
            an unknown group name               | (a)        | a    | <${y}>     | <>
            """)
    @DisplayName("a replacement inserts the groups of each match")
    void whenReplacementReferencesGroupsThenGroupsAreInserted(String description, String pattern, String text,
            String replacement, String expected) {
        assertThat(PatternsFunctionLibrary.replaceAll(Value.of(text), Value.of(pattern), Value.of(replacement)))
                .isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            a separator between parts           | ,     | a,b,c   | ["a","b","c"]
            empty parts are kept                | ,     | a,,b,   | ["a","","b",""]
            empty parts at both ends are kept   | ,     | ,a,     | ["","a",""]
            empty matches split every character | x*    | ab      | ["","a","b",""]
            no match keeps the text             | ;     | abc     | ["abc"]
            """)
    @DisplayName("split divides the text at each match")
    void whenSplittingThenTextIsDividedAtMatches(String description, String pattern, String text, String expected) {
        assertThat(ValueJsonMarshaller.toJsonString(PatternsFunctionLibrary.split(Value.of(pattern), Value.of(text))))
                .isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            Unicode word characters             | \\w+          | caf\u00e9   | caf\u00e9
            ASCII word characters on request    | (?-u:\\w)+    | caf\u00e9   | caf
            Unicode letters by category         | \\p{L}+       | caf\u00e9   | caf\u00e9
            case folding follows Unicode        | (?i)\u00e9     | \u00c9      | \u00c9
            an escaped metacharacter is literal | a\\.b         | a.b         | a.b
            """)
    @DisplayName("regular expressions follow the syntax and the Unicode classes of the regex crate")
    void whenRegexUsesClassesThenSemanticsOfRegexCrateApply(String description, String pattern, String text,
            String firstMatch) {
        val result = PatternsFunctionLibrary.findMatchesLimited(Value.of(pattern), Value.of(text), Value.of(1));
        assertThat(result).isEqualTo(Value.ofArray(Value.of(firstMatch)));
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
    @DisplayName("a limit larger than 2^32 is clamped to the 10,000 cap, not wrapped to zero")
    void whenLimitExceedsIntRangeThenClampedToMaxMatchesNotWrapped() {
        val manyMatches = "a ".repeat(20);
        val hugeLimit   = Value.of(BigDecimal.valueOf(1L << 32));
        val result      = PatternsFunctionLibrary.findMatchesLimited((TextValue) Value.of("a"),
                (TextValue) Value.of(manyMatches), (NumberValue) hugeLimit);
        assertThat(result).isInstanceOfSatisfying(ArrayValue.class, array -> assertThat(array).hasSize(20));
    }

    @Test
    @DisplayName("a submatch limit larger than 2^32 is clamped to the cap, not wrapped to zero")
    void whenSubmatchLimitExceedsIntRangeThenClampedToMaxMatchesNotWrapped() {
        val manyMatches = "a ".repeat(20);
        val hugeLimit   = Value.of(BigDecimal.valueOf(1L << 32));
        val result      = PatternsFunctionLibrary.findAllSubmatchLimited((TextValue) Value.of("(a)"),
                (TextValue) Value.of(manyMatches), (NumberValue) hugeLimit);
        assertThat(result).isInstanceOfSatisfying(ArrayValue.class, array -> assertThat(array).hasSize(20));
    }

    @Test
    void whenErrorOccursThenMessageIncludesPositionInformation() {
        val result = PatternsFunctionLibrary.matchGlob((TextValue) Value.of("test[unclosed"),
                (TextValue) Value.of("test"), ArrayValue.builder().build());

        assertThat(result).isEqualTo(Value.error(PatternsFunctionLibrary.ERROR_UNCLOSED_CHAR_CLASS.formatted(4)));
    }

    @Test
    void whenRealWorldUseCasesThenWorkCorrectly() {
        assertMatch("api.*.read", "api.users.read", true, ".");
        assertMatch("api.**.read", "api.v1.users.read", true, ".");

        val emails = PatternsFunctionLibrary.findMatches(Value.of("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}"),
                Value.of("user@example.com"));
        assertThat(emails).isInstanceOf(ArrayValue.class)
                .satisfies(actual -> assertThat((ArrayValue) actual).hasSize(1));

        val arn = PatternsFunctionLibrary.findAllSubmatch(Value.of("arn:aws:([^:]+):([^:]+):([^:]+):(.+)"),
                Value.of("arn:aws:s3:us-east-1:123456789012:bucket/key"));
        assertThat(arn).isInstanceOf(ArrayValue.class);
        val arnArray = (ArrayValue) arn;
        val match    = (ArrayValue) arnArray.getFirst();
        assertThat(match).satisfies(actual -> assertThat(actual.get(1)).isEqualTo(Value.of("s3")),
                actual -> assertThat(actual.get(4)).isEqualTo(Value.of("bucket/key")));

        val userInput = "project-*-staging";
        val escaped   = PatternsFunctionLibrary.escapeGlob(Value.of(userInput));
        assertThat(escaped).isInstanceOf(TextValue.class);
        val pattern = ((TextValue) escaped).value() + ":**";
        assertMatch(pattern, "project-*-staging:module:action", true, ":");

        val redacted = PatternsFunctionLibrary.replaceAll(Value.of("SSN: 123-45-6789"),
                Value.of("\\d{3}-\\d{2}-\\d{4}"), Value.of("[REDACTED]"));
        assertThat(redacted).isInstanceOf(TextValue.class).isEqualTo(Value.of("SSN: [REDACTED]"));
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
