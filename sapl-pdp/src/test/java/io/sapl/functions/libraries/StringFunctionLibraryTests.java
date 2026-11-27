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

import io.sapl.api.model.*;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("StringFunctionLibrary")
class StringFunctionLibraryTests {

    private static NumberValue number(String value) {
        return (NumberValue) Value.of(new BigDecimal(value));
    }

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new StringFunctionLibrary())).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            CTHULHU                  | cthulhu
            necronomicon             | necronomicon
            aZaThOtH                 | azathoth
            YOG-SOTHOTH              | yog-sothoth
            The Elder Things         | the elder things
            """)
    void toLowerCaseConvertsTextToLowercase(String input, String expected) {
        val result = (TextValue) StringFunctionLibrary.toLowerCase((TextValue) Value.of(input));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            yog-sothoth              | YOG-SOTHOTH
            SHUB-NIGGURATH           | SHUB-NIGGURATH
            NyArLaThOtEp             | NYARLATHOTEP
            hastur                   | HASTUR
            The Deep Ones            | THE DEEP ONES
            """)
    void toUpperCaseConvertsTextToUppercase(String input, String expected) {
        val result = (TextValue) StringFunctionLibrary.toUpperCase((TextValue) Value.of(input));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} equals {1} ignoring case")
    @CsvSource(delimiter = '|', textBlock = """
            Cthulhu       | CTHULHU       | true
            necronomicon  | NECRONOMICON  | true
            Dagon         | Hydra         | false
            Azathoth      | azathoth      | true
            elder         | ELDER         | true
            shoggoth      | Byakhee       | false
            """)
    void equalsIgnoreCaseComparesTextCaseInsensitively(String input1, String input2, boolean expected) {
        val result = (BooleanValue) StringFunctionLibrary.equalsIgnoreCase((TextValue) Value.of(input1),
                (TextValue) Value.of(input2));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "trim: [{0}] -> [{1}]")
    @CsvSource(delimiter = '|', textBlock = """
            '  elder sign  '                  | elder sign
            '\t
            ph''nglui mglw''nafh
            \t'    | ph'nglui mglw'nafh
            '  iä  iä  cthulhu  fhtagn  '     | iä  iä  cthulhu  fhtagn
            '   '                             | ''
            'no whitespace'                   | no whitespace
            """)
    void trimRemovesLeadingAndTrailingWhitespace(String input, String expected) {
        val result = (TextValue) StringFunctionLibrary.trim((TextValue) Value.of(input));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "trimStart: [{0}] -> [{1}]")
    @CsvSource(delimiter = '|', textBlock = """
            '  summon the old ones'     | 'summon the old ones'
            '  dark ritual  '           | 'dark ritual  '
            '\t
            text'                  | text
            'no leading space'          | 'no leading space'
            """)
    void trimStartRemovesLeadingWhitespaceOnly(String input, String expected) {
        val result = (TextValue) StringFunctionLibrary.trimStart((TextValue) Value.of(input));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "trimEnd: [{0}] -> [{1}]")
    @CsvSource(delimiter = '|', textBlock = """
            'the stars are right  '     | 'the stars are right'
            '  madness approaches  '    | '  madness approaches'
            'text\t
            '                  | text
            'no trailing space'         | 'no trailing space'
            """)
    void trimEndRemovesTrailingWhitespaceOnly(String input, String expected) {
        val result = (TextValue) StringFunctionLibrary.trimEnd((TextValue) Value.of(input));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "isBlank: [{0}] -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            ''                    | true
            '   \t
              '           | true
            '  tekeli-li  '       | false
            text                  | false
            ' '                   | true
            """)
    void isBlankDetectsEmptyOrWhitespaceOnlyText(String input, boolean expected) {
        val result = (BooleanValue) StringFunctionLibrary.isBlank((TextValue) Value.of(input));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} contains {1} -> {2}")
    @CsvSource(delimiter = '|', textBlock = """
            'eldritch horror from beyond' | horror         | true
            'madness reigns'              | sanity         | false
            'The Cultist'                 | cultist        | false
            'necronomicon'                | nom            | true
            'R''lyeh'                     | lyeh           | true
            """)
    void containsSearchesForSubstring(String text, String substring, boolean expected) {
        val result = (BooleanValue) StringFunctionLibrary.contains((TextValue) Value.of(text),
                (TextValue) Value.of(substring));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} starts with {1} -> {2}")
    @CsvSource(delimiter = '|', textBlock = """
            'ritual of summoning'  | ritual      | true
            'summoning ritual'     | banishing   | false
            Necronomicon           | necro       | false
            Necronomicon           | Necro       | true
            'elder things'         | elder       | true
            """)
    void startsWithChecksForPrefix(String text, String prefix, boolean expected) {
        val result = (BooleanValue) StringFunctionLibrary.startsWith((TextValue) Value.of(text),
                (TextValue) Value.of(prefix));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} ends with {1} -> {2}")
    @CsvSource(delimiter = '|', textBlock = """
            'forbidden tome'   | tome      | true
            'ancient scroll'   | tome      | false
            manuscript         | SCRIPT    | false
            manuscript         | script    | true
            'deep ones'        | ones      | true
            """)
    void endsWithChecksForSuffix(String text, String suffix, boolean expected) {
        val result = (BooleanValue) StringFunctionLibrary.endsWith((TextValue) Value.of(text),
                (TextValue) Value.of(suffix));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "length of {0} is {1}")
    @CsvSource(delimiter = '|', textBlock = """
            Hastur          | 6
            ''              | 0
            Yog-Sothoth     | 11
            'a b c'         | 5
            Nyarlathotep    | 12
            """)
    void lengthCountsCharacters(String input, int expected) {
        val result = (NumberValue) StringFunctionLibrary.length((TextValue) Value.of(input));
        assertThat(result.value().intValue()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "isEmpty: [{0}] -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            ''              | true
            spells          | false
            '   '           | false
            'x'             | false
            """)
    void isEmptyChecksForZeroLength(String input, boolean expected) {
        val result = (BooleanValue) StringFunctionLibrary.isEmpty((TextValue) Value.of(input));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "substring({0}, {1}) -> {2}")
    @CsvSource(delimiter = '|', textBlock = """
            'elder cultist'  | 6  | cultist
            shoggoth         | 0  | shoggoth
            nightgaunt       | 5  | gaunt
            'deep one'       | 5  | 'one'
            """)
    void substringExtractsFromStartToEnd(String text, int start, String expected) {
        val result = (TextValue) StringFunctionLibrary.substring((TextValue) Value.of(text), Value.of(start));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "substring({0}, {1}) -> error")
    @CsvSource(delimiter = '|', textBlock = """
            nightgaunt  | -1
            byakhee     | 100
            text        | 10
            """)
    void substringReturnsErrorForInvalidIndices(String text, int start) {
        val result = StringFunctionLibrary.substring((TextValue) Value.of(text), Value.of(start));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void substringWhenStartIndexExceedsIntegerRangeThenReturnsError() {
        val result = StringFunctionLibrary.substring((TextValue) Value.of("text"), number("4294967296"));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void substringWhenStartIndexIsFractionalThenReturnsError() {
        val result = StringFunctionLibrary.substring((TextValue) Value.of("text"), number("1.5"));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "substringRange({0}, {1}, {2}) -> {3}")
    @CsvSource(delimiter = '|', textBlock = """
            'summoning ritual'  | 10 | 16 | ritual
            'elder things'      | 0  | 5  | elder
            'deep one'          | 4  | 4  | ''
            'mi-go'             | 0  | 2  | mi
            Nyarlathotep        | 5  | 10 | athot
            """)
    void substringRangeExtractsBetweenIndices(String text, int start, int end, String expected) {
        val result = (TextValue) StringFunctionLibrary.substringRange((TextValue) Value.of(text), Value.of(start),
                Value.of(end));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "substringRange({0}, {1}, {2}) -> error")
    @CsvSource(delimiter = '|', textBlock = """
            'mi-go'  | 5   | 2
            dagon    | -1  | 3
            hydra    | 0   | 100
            text     | 10  | 5
            """)
    void substringRangeReturnsErrorForInvalidIndices(String text, int start, int end) {
        Value result = StringFunctionLibrary.substringRange((TextValue) Value.of(text), Value.of(start), Value.of(end));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void substringRangeWhenEndIndexExceedsIntegerRangeThenReturnsError() {
        val result = StringFunctionLibrary.substringRange((TextValue) Value.of("text"), Value.of(0),
                number("4294967296"));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "indexOf({0}, {1}) -> {2}")
    @CsvSource(delimiter = '|', textBlock = """
            'necronomicon:page:13'  | ':'        | 12
            'elder sign'            | pentagram  | -1
            'cthulhu fhtagn'        | cthulhu    | 0
            'ia ia cthulhu'         | ia         | 0
            shoggoth                | goth       | 4
            """)
    void indexOfFindsFirstOccurrence(String text, String substring, int expected) {
        val result = (NumberValue) StringFunctionLibrary.indexOf((TextValue) Value.of(text),
                (TextValue) Value.of(substring));
        assertThat(result.value().intValue()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "lastIndexOf({0}, {1}) -> {2}")
    @CsvSource(delimiter = '|', textBlock = """
            'ia ia cthulhu fhtagn'  | ia      | 3
            'ancient tome'          | scroll  | -1
            shoggoth                | shog    | 0
            'ia ia ia'              | ia      | 6
            'a b a b'               | a       | 4
            """)
    void lastIndexOfFindsLastOccurrence(String text, String substring, int expected) {
        val result = (NumberValue) StringFunctionLibrary.lastIndexOf((TextValue) Value.of(text),
                (TextValue) Value.of(substring));
        assertThat(result.value().intValue()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "join([{0}], {1}) -> {2}")
    @CsvSource(delimiter = '|', textBlock = """
            'Cthulhu,Hastur,Azathoth'  | ', '  | 'Cthulhu, Hastur, Azathoth'
            ''                         | ','   | ''
            Nyarlathotep               | '|'   | Nyarlathotep
            'a,b,c'                    | '-'   | 'a-b-c'
            """)
    void joinCombinesArrayElementsWithDelimiter(String elements, String delimiter, String expected) {
        val builder = ArrayValue.builder();
        if (!elements.isEmpty()) {
            for (String element : elements.split(",")) {
                builder.add(Value.of(element));
            }
        }
        val result = (TextValue) StringFunctionLibrary.join(builder.build(), (TextValue) Value.of(delimiter));
        assertThat(result.value()).isEqualTo(expected);
    }

    @Test
    void joinReturnsErrorWhenTextFollowedByNumber() {
        val builder = ArrayValue.builder();
        builder.add(Value.of("text"));
        builder.add(Value.of(42));
        Value result = StringFunctionLibrary.join(builder.build(), (TextValue) Value.of(","));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void joinReturnsErrorWhenNumberFollowedByText() {
        val builder = ArrayValue.builder();
        builder.add(Value.of(42));
        builder.add(Value.of("text"));
        Value result = StringFunctionLibrary.join(builder.build(), (TextValue) Value.of(","));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void joinReturnsErrorForBooleanElements() {
        val builder = ArrayValue.builder();
        builder.add(Value.of(true));
        builder.add(Value.of(false));
        Value result = StringFunctionLibrary.join(builder.build(), (TextValue) Value.of(","));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @MethodSource
    @DisplayName("join keeps empty elements as fields")
    @ParameterizedTest(name = "join({0}, \",\") -> \"{1}\"")
    void whenJoiningEmptyElementsThenEveryElementKeepsItsDelimiter(List<String> elements, String expected) {
        val builder = ArrayValue.builder();
        elements.forEach(element -> builder.add(Value.of(element)));

        val result = StringFunctionLibrary.join(builder.build(), (TextValue) Value.of(","));

        assertThat(result).isEqualTo(Value.of(expected));
    }

    private static Stream<Arguments> whenJoiningEmptyElementsThenEveryElementKeepsItsDelimiter() {
        return Stream.of(arguments(List.of("", "a"), ",a"), arguments(List.of("", "", ""), ",,"),
                arguments(List.of("", "", "a", ""), ",,a,"), arguments(List.of("a", "", "b"), "a,,b"));
    }

    @ParameterizedTest(name = "concat({0}) -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            'necro,nomicon'                                      | necronomicon
            'Ph''nglui ,mglw''nafh ,Cthulhu ,R''lyeh'            | 'Ph''nglui mglw''nafh Cthulhu R''lyeh'
            'Yog-Sothoth'                                        | Yog-Sothoth
            'a,b,c,d,e'                                          | abcde
            """)
    void concatCombinesMultipleStrings(String parts, String expected) {
        String[]    partsArray = parts.split(",");
        TextValue[] values     = new TextValue[partsArray.length];
        for (int i = 0; i < partsArray.length; i++) {
            values[i] = (TextValue) Value.of(partsArray[i]);
        }
        val result = (TextValue) StringFunctionLibrary.concat(values);
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "replace({0}, {1}, {2}) -> {3}")
    @CsvSource(delimiter = '|', textBlock = """
            'madness and madness and more madness'  | madness  | sanity  | 'sanity and sanity and more sanity'
            'ancient ritual'                        | modern   | elder   | 'ancient ritual'
            'horror horror'                         | horror   | terror  | 'terror terror'
            abcabc                                  | a        | x       | xbcxbc
            """)
    void replaceReplacesAllOccurrences(String text, String target, String replacement, String expected) {
        val result = (TextValue) StringFunctionLibrary.replace((TextValue) Value.of(text), (TextValue) Value.of(target),
                (TextValue) Value.of(replacement));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "replace with empty target returns error")
    @ValueSource(strings = { "text", "another", "something" })
    void replaceReturnsErrorForEmptyTarget(String text) {
        val result = StringFunctionLibrary.replace((TextValue) Value.of(text), (TextValue) Value.of(""),
                (TextValue) Value.of("x"));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "replaceFirst({0}, {1}, {2}) -> {3}")
    @CsvSource(delimiter = '|', textBlock = """
            'horror upon horror'  | horror  | terror  | 'terror upon horror'
            'elder sign'          | yellow  | black   | 'elder sign'
            'a b a b'             | a       | x       | 'x b a b'
            abcabc                | bc      | XY      | aXYabc
            """)
    void replaceFirstReplacesOnlyFirstOccurrence(String text, String target, String replacement, String expected) {
        val result = (TextValue) StringFunctionLibrary.replaceFirst((TextValue) Value.of(text),
                (TextValue) Value.of(target), (TextValue) Value.of(replacement));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "replaceFirst with empty target returns error")
    @ValueSource(strings = { "text", "another", "something" })
    void replaceFirstReturnsErrorForEmptyTarget(String text) {
        val result = StringFunctionLibrary.replaceFirst((TextValue) Value.of(text), (TextValue) Value.of(""),
                (TextValue) Value.of("x"));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void replaceFirstWhenReplacementContainsGroupSyntaxThenTreatsReplacementAsLiteral() {
        val result = (TextValue) StringFunctionLibrary.replaceFirst((TextValue) Value.of("cat cat"),
                (TextValue) Value.of("cat"), (TextValue) Value.of("$1"));
        assertThat(result.value()).isEqualTo("$1 cat");
    }

    @ParameterizedTest(name = "leftPad({0}, {1}, {2}) -> {3}")
    @CsvSource(delimiter = '|', textBlock = """
            '13' | 5 | '0' | '00013'
            Nyarlathotep | 5 | x | Nyarlathotep
            ritual | 10 | ' ' | '    ritual'
            abc | 7 | '-' | '----abc'
            """)
    void leftPadAddsLeadingPadding(String text, int length, String padChar, String expected) {
        val result = (TextValue) StringFunctionLibrary.leftPad((TextValue) Value.of(text), Value.of(length),
                (TextValue) Value.of(padChar));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "leftPad with multi-char pad returns error")
    @ValueSource(strings = { "xx", "ab", "---" })
    void leftPadReturnsErrorForMultiCharacterPad(String padChar) {
        val result = StringFunctionLibrary.leftPad((TextValue) Value.of("text"), Value.of(10),
                (TextValue) Value.of(padChar));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void leftPadWhenTargetLengthExceedsIntegerRangeThenReturnsError() {
        val result = StringFunctionLibrary.leftPad((TextValue) Value.of("text"), number("4294967296"),
                (TextValue) Value.of("0"));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "rightPad({0}, {1}, {2}) -> {3}")
    @CsvSource(delimiter = '|', textBlock = """
            cult | 10 | '-' | 'cult------'
            'Shub-Niggurath' | 5 | x | 'Shub-Niggurath'
            tome | 10 | ' ' | 'tome      '
            abc | 7 | '*' | 'abc****'
            """)
    void rightPadAddsTrailingPadding(String text, int length, String padChar, String expected) {
        val result = (TextValue) StringFunctionLibrary.rightPad((TextValue) Value.of(text), Value.of(length),
                (TextValue) Value.of(padChar));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "rightPad with multi-char pad returns error")
    @ValueSource(strings = { "ab", "xyz", "--" })
    void rightPadReturnsErrorForMultiCharacterPad(String padChar) {
        val result = StringFunctionLibrary.rightPad((TextValue) Value.of("text"), Value.of(10),
                (TextValue) Value.of(padChar));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void rightPadWhenTargetLengthIsFractionalThenReturnsError() {
        val result = StringFunctionLibrary.rightPad((TextValue) Value.of("text"), number("5.5"),
                (TextValue) Value.of("0"));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "repeat({0}, {1}) -> {2}")
    @CsvSource(delimiter = '|', textBlock = """
            'ia! ' | 3 | 'ia! ia! ia! '
            cthulhu | 0 | ''
            fhtagn | 1 | fhtagn
            x | 5 | xxxxx
            abc | 3 | abcabcabc
            """)
    void repeatRepeatsStringMultipleTimes(String text, int count, String expected) {
        val result = (TextValue) StringFunctionLibrary.repeat((TextValue) Value.of(text), Value.of(count));
        assertThat(result.value()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "repeat with count {0} returns error")
    @ValueSource(ints = { -1, -10, 10_001, 20_000 })
    void repeatReturnsErrorForInvalidCount(int count) {
        val result = StringFunctionLibrary.repeat((TextValue) Value.of("x"), Value.of(count));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void repeatWhenCountExceedsIntegerRangeThenReturnsError() {
        val result = StringFunctionLibrary.repeat((TextValue) Value.of("x"), number("4294967296"));
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "repeat handles maximum allowed count")
    @ValueSource(ints = { 10_000, 9_999, 5_000 })
    void repeatHandlesLargeValidCounts(int count) {
        val result = (TextValue) StringFunctionLibrary.repeat((TextValue) Value.of("x"), Value.of(count));
        assertThat(result.value().length()).isEqualTo(count);
    }

    @ParameterizedTest(name = "reverse({0}) -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            cthulhu | uhluhtc
            fhtagn | ngathf
            '' | ''
            R | R
            rotator | rotator
            abc | cba
            'ia ia' | 'ai ai'
            """)
    void reverseReversesCharacterOrder(String input, String expected) {
        val result = (TextValue) StringFunctionLibrary.reverse((TextValue) Value.of(input));
        assertThat(result.value()).isEqualTo(expected);
    }

    @Test
    void leftPadWhenTargetLengthExceedsMaximumThenError() {
        val result = StringFunctionLibrary.leftPad((TextValue) Value.of("x"), Value.of(1_000_000),
                (TextValue) Value.of("0"));

        assertThat(result).isInstanceOf(ErrorValue.class);
        assertThat(((ErrorValue) result).message()).contains("exceeds maximum");
    }

    @Test
    void rightPadWhenTargetLengthExceedsMaximumThenError() {
        val result = StringFunctionLibrary.rightPad((TextValue) Value.of("x"), Value.of(1_000_000),
                (TextValue) Value.of("0"));

        assertThat(result).isInstanceOf(ErrorValue.class);
        assertThat(((ErrorValue) result).message()).contains("exceeds maximum");
    }

    @Nested
    @DisplayName("locale-independent case normalization")
    class LocaleIndependence {

        private Locale originalDefault;

        @BeforeEach
        void pinTurkishLocale() {
            originalDefault = Locale.getDefault();
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        }

        @AfterEach
        void restoreLocale() {
            Locale.setDefault(originalDefault);
        }

        @Test
        @DisplayName("toLowerCase folds ASCII identifiers regardless of the JVM default locale")
        void toLowerCaseUnderTurkishLocaleStillFoldsAsciiIToAsciiI() {
            val result = (TextValue) StringFunctionLibrary.toLowerCase((TextValue) Value.of("ADMIN"));
            assertThat(result.value()).isEqualTo("admin").doesNotContain("ı");
        }

        @Test
        @DisplayName("toUpperCase folds ASCII identifiers regardless of the JVM default locale")
        void toUpperCaseUnderTurkishLocaleStillFoldsAsciiIToAsciiI() {
            val result = (TextValue) StringFunctionLibrary.toUpperCase((TextValue) Value.of("admin"));
            assertThat(result.value()).isEqualTo("ADMIN").doesNotContain("İ");
        }
    }

    @Nested
    @DisplayName("output size limit")
    class OutputSizeLimit {

        @Test
        @DisplayName("repeat returns error when input length times count would exceed the output limit")
        void whenRepeatOutputExceedsLimitThenReturnsError() {
            val unit   = (TextValue) Value.of("x".repeat(1_100));
            val result = StringFunctionLibrary.repeat(unit, Value.of(10_000));
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("replace returns error when expanding replacement would exceed the output limit")
        void whenReplaceOutputExceedsLimitThenReturnsError() {
            val text        = (TextValue) Value.of("a".repeat(1_000_000));
            val target      = (TextValue) Value.of("a");
            val replacement = (TextValue) Value.of("x".repeat(11));
            val result      = StringFunctionLibrary.replace(text, target, replacement);
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("concat returns error when the combined length would exceed the output limit")
        void whenConcatOutputExceedsLimitThenReturnsError() {
            val part  = (TextValue) Value.of("x".repeat(1_000_000));
            val parts = new TextValue[11];
            for (int i = 0; i < parts.length; i++) {
                parts[i] = part;
            }
            val result = StringFunctionLibrary.concat(parts);
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("join returns error when the combined length would exceed the output limit")
        void whenJoinOutputExceedsLimitThenReturnsError() {
            val builder = ArrayValue.builder();
            for (int i = 0; i < 11; i++) {
                builder.add(Value.of("x".repeat(1_000_000)));
            }
            val result = StringFunctionLibrary.join(builder.build(), (TextValue) Value.of(","));
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        @Test
        @DisplayName("repeat still succeeds for output just within the limit")
        void whenRepeatOutputWithinLimitThenSucceeds() {
            val unit   = (TextValue) Value.of("x".repeat(1_000));
            val result = StringFunctionLibrary.repeat(unit, Value.of(9_000));
            assertThat(result).isInstanceOf(TextValue.class);
            assertThat(((TextValue) result).value()).hasSize(9_000_000);
        }
    }
}
