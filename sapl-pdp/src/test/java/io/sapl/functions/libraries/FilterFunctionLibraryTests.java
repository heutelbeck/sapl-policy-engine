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

import io.sapl.api.functions.FunctionInvocation;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for FilterFunctionLibrary using new Value model.
 */
@DisplayName("FilterFunctionLibrary")
class FilterFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new FilterFunctionLibrary())).doesNotThrowAnyException();
    }

    @Test
    void blackenNoArgumentsReturnsError() {
        assertThat(FilterFunctionLibrary.blacken()).isInstanceOf(ErrorValue.class);
    }

    @Test
    void blackenNonStringTextReturnsError() {
        val nonStringValue = Value.of(9999);
        assertThat(FilterFunctionLibrary.blacken(nonStringValue)).isInstanceOf(ErrorValue.class);
    }

    @Test
    void blackenTooManyArgumentsReturnsError() {
        val params = new Value[] { Value.of("test"), Value.of(2), Value.of(2), Value.of("*"), Value.of(2),
                Value.of(2) };
        assertThat(FilterFunctionLibrary.blacken(params))
                .isEqualTo(Value.error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETERS_COUNT));
    }

    @Test
    void blackenNegativeDiscloseLeftReturnsError() {
        val text               = Value.of("test");
        val negativeDisclosure = Value.of(-1);
        assertThat(FilterFunctionLibrary.blacken(text, negativeDisclosure)).isEqualTo(
                Value.error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_DISCLOSE_LEFT.formatted(negativeDisclosure)));
    }

    @Test
    void blackenNegativeDiscloseRightReturnsError() {
        val text                  = Value.of("test");
        val discloseLeft          = Value.of(2);
        val negativeDiscloseRight = Value.of(-1);
        assertThat(FilterFunctionLibrary.blacken(text, discloseLeft, negativeDiscloseRight)).isEqualTo(Value
                .error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_DISCLOSE_RIGHT.formatted(negativeDiscloseRight)));
    }

    @Test
    void blackenNonStringReplacementReturnsError() {
        val text                 = Value.of("test");
        val discloseLeft         = Value.of(2);
        val discloseRight        = Value.of(2);
        val nonStringReplacement = Value.of(13);
        assertThat(FilterFunctionLibrary.blacken(text, discloseLeft, discloseRight, nonStringReplacement)).isEqualTo(
                Value.error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_REPLACEMENT.formatted(nonStringReplacement)));
    }

    @Test
    void blackenNegativeLengthReturnsError() {
        val text           = Value.of("test");
        val discloseLeft   = Value.of(2);
        val discloseRight  = Value.of(2);
        val replacement    = Value.of("*");
        val negativeLength = Value.of(-1);
        assertThat(FilterFunctionLibrary.blacken(text, discloseLeft, discloseRight, replacement, negativeLength))
                .isEqualTo(Value
                        .error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_BLACKEN_LENGTH.formatted(negativeLength)));
    }

    @Test
    void blackenNonNumericLengthReturnsError() {
        val text             = Value.of("test");
        val discloseLeft     = Value.of(2);
        val discloseRight    = Value.of(2);
        val replacement      = Value.of("*");
        val nonNumericLength = Value.of("bad");
        assertThat(FilterFunctionLibrary.blacken(text, discloseLeft, discloseRight, replacement, nonNumericLength))
                .isEqualTo(Value.error(
                        FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_BLACKEN_LENGTH.formatted(nonNumericLength)));
    }

    @Test
    void blackenFractionalDiscloseLeftReturnsError() {
        val text       = Value.of("test");
        val fractional = Value.of(2.5);
        assertThat(FilterFunctionLibrary.blacken(text, fractional)).isEqualTo(
                Value.error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_DISCLOSE_LEFT.formatted(fractional)));
    }

    @Test
    void blackenFractionalDiscloseRightReturnsError() {
        val text         = Value.of("test");
        val discloseLeft = Value.of(2);
        val fractional   = Value.of(2.5);
        assertThat(FilterFunctionLibrary.blacken(text, discloseLeft, fractional)).isEqualTo(
                Value.error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_DISCLOSE_RIGHT.formatted(fractional)));
    }

    @Test
    void blackenFractionalLengthReturnsError() {
        val text          = Value.of("test");
        val discloseLeft  = Value.of(2);
        val discloseRight = Value.of(2);
        val replacement   = Value.of("*");
        val fractional    = Value.of(2.5);
        assertThat(FilterFunctionLibrary.blacken(text, discloseLeft, discloseRight, replacement, fractional)).isEqualTo(
                Value.error(FilterFunctionLibrary.ERROR_ILLEGAL_PARAMETER_BLACKEN_LENGTH.formatted(fractional)));
    }

    @ParameterizedTest(name = "Blacken {0}: left={1}, right={2}, replacement={3} -> {4}")
    @CsvSource(delimiter = '|', textBlock = """
            Necronomicon      | 5 | 3 | *   | Necro****con
            Cthulhu           | 2 | 2 | X   | CtXXXhu
            Yog-Sothoth       | 3 | 0 | #   | Yog########
            Azathoth          | 0 | 4 | *   | ****hoth
            R'lyeh            | 1 | 1 | █   | R████h
            Miskatonic        | 0 | 0 | *   | **********
            Innsmouth         | 10| 10| *   | Innsmouth
            Arkham            | 3 | 2 | ░   | Ark░am
            Dunwich           | 4 | 4 | ▓   | Dunwich
            Kadath            | 2 | 1 | ◼   | Ka◼◼◼h
            """)
    void blackenVariousInputsRedactsCorrectly(String text, int discloseLeft, int discloseRight, String replacement,
            String expected) {
        val result = FilterFunctionLibrary.blacken(Value.of(text), Value.of(discloseLeft), Value.of(discloseRight),
                Value.of(replacement));

        assertThat(result).isInstanceOf(TextValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}: left={1}, right={2}, overrideLength={3} -> {4}")
    @CsvSource(delimiter = '|', textBlock = """
            Necronomicon | 3 | 3 | 2  | Nec**con
            Necronomicon | 3 | 3 | 10 | Nec**********con
            Cthulhu      | 2 | 2 | 10 | Ct**********hu
            Yog-Sothoth  | 3 | 4 | 0  | Yoghoth
            Azathoth     | 4 | 0 | 2  | Azat**
            """)
    void blackenWithLengthOverrideRedactsWithCustomLength(String text, int discloseLeft, int discloseRight,
            int blackenLength, String expected) {
        val result = FilterFunctionLibrary.blacken(Value.of(text), Value.of(discloseLeft), Value.of(discloseRight),
                Value.of("*"), Value.of(blackenLength));

        assertThat(result).isInstanceOf(TextValue.class).isEqualTo(Value.of(expected));
    }

    @Test
    void blackenFullyDisclosedReturnsOriginal() {
        val result = FilterFunctionLibrary.blacken(Value.of("Shub-Niggurath"), Value.of(7), Value.of(7), Value.of("*"));

        assertThat(result).isInstanceOf(TextValue.class).isEqualTo(Value.of("Shub-Niggurath"));
    }

    @Test
    void blackenFullyBlackenedReplacesAll() {
        val result = FilterFunctionLibrary.blacken(Value.of("Yog-Sothoth"), Value.of(0), Value.of(0), Value.of("#"));

        assertThat(result).isInstanceOf(TextValue.class).isEqualTo(Value.of("###########"));
    }

    @Test
    void blackenMultiCharacterReplacementRepeatsReplacement() {
        val result = FilterFunctionLibrary.blacken(Value.of("Nyarlathotep"), Value.of(4), Value.of(4),
                Value.of("[REDACTED]"));

        assertThat(result).isInstanceOf(TextValue.class)
                .isEqualTo(Value.of("Nyar[REDACTED][REDACTED][REDACTED][REDACTED]otep"));
    }

    @Test
    void blackenUnicodeCharactersHandlesCorrectly() {
        val result = FilterFunctionLibrary.blacken(Value.of("古のもの"), Value.of(1), Value.of(1), Value.of("█"));

        assertThat(result).isInstanceOf(TextValue.class).isEqualTo(Value.of("古██の"));
    }

    @Test
    void blackenEmptyReplacementWithZeroLengthPreservesEnds() {
        val result = FilterFunctionLibrary.blacken(Value.of("Nyarlathotep"), Value.of(4), Value.of(4), Value.of(""),
                Value.of(0));

        assertThat(result).isInstanceOf(TextValue.class).isEqualTo(Value.of("Nyarotep"));
    }

    @Test
    void blackenEmptyStringReturnsEmpty() {
        val result = FilterFunctionLibrary.blacken(Value.of(""));

        assertThat(result).isInstanceOf(TextValue.class).isEqualTo(Value.of(""));
    }

    @Test
    void blackenSingleCharacterBlackensCorrectly() {
        val result = FilterFunctionLibrary.blacken(Value.of("R"), Value.of(0), Value.of(0));

        assertThat(result).isInstanceOf(TextValue.class).isEqualTo(Value.of("X"));
    }

    @Test
    void blackenSingleCharacterFullyDisclosedReturnsOriginal() {
        val result = FilterFunctionLibrary.blacken(Value.of("R"), Value.of(1), Value.of(0));

        assertThat(result).isInstanceOf(TextValue.class).isEqualTo(Value.of("R"));
    }

    @Test
    void blackenLongIncantationRedactsLargeText() {
        val incantation   = "Ph'nglui mglw'nafh Cthulhu R'lyeh wgah'nagl fhtagn";
        val discloseLeft  = Value.of(10);
        val discloseRight = Value.of(10);
        val replacement   = Value.of("*");

        val result = FilterFunctionLibrary.blacken(Value.of(incantation), discloseLeft, discloseRight, replacement);

        val expected = "Ph'nglui m******************************agl fhtagn";
        assertThat(result).isInstanceOf(TextValue.class).isEqualTo(Value.of(expected));
    }

    @Test
    void blackenVeryLongTextHandlesCorrectly() {
        val longIncantation = "Ph'nglui mglw'nafh Cthulhu R'lyeh wgah'nagl fhtagn ".repeat(100);
        val result          = FilterFunctionLibrary.blacken(Value.of(longIncantation), Value.of(10), Value.of(10));

        assertThat(result).isInstanceOf(TextValue.class);
        val resultText = ((TextValue) result).value();
        assertThat(resultText).satisfies(actual -> assertThat(actual.length()).isEqualTo(longIncantation.length()),
                actual -> assertThat(actual.substring(0, 10)).isEqualTo(longIncantation.substring(0, 10)),
                actual -> assertThat(actual.substring(actual.length() - 10))
                        .isEqualTo(longIncantation.substring(longIncantation.length() - 10)));
    }

    @ParameterizedTest(name = "blacken: {0} with replacement={1}, left={2}, right={3}, length={4}")
    @CsvSource(delimiter = '|', nullValues = "null", textBlock = """
            Necronomicon | * | 5 | 3 | null | Necro****con
            Cthulhu      | X | 2 | 2 | 10   | CtXXXXXXXXXXhu
            Yog-Sothoth  | # | 3 | 4 | 0    | Yoghoth
            Azathoth     | * | 4 | 0 | 2    | Azat**
            R'lyeh       | █ | 1 | 1 | null | R████h
            """)
    void blackenVariousInputsRedactsCorrectly(String text, String replacement, int left, int right, Integer length,
            String expected) {
        val parameters = new ArrayList<Value>(
                List.of(Value.of(text), Value.of(left), Value.of(right), Value.of(replacement)));
        if (length != null) {
            parameters.add(Value.of(length));
        }
        val result = FilterFunctionLibrary.blacken(parameters.toArray(Value[]::new));
        assertThat(result).isEqualTo(Value.of(expected));
    }

    @DisplayName("blacken discloses and masks Unicode code points")
    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', nullValues = "null", textBlock = """
            fully masked | a\uD83D\uDE42b | 0 | 0 | X | null | XXX
            left whole emoji | a\uD83D\uDE42b | 2 | 0 | X | null | a\uD83D\uDE42X
            right whole emoji | a\uD83D\uDE42b | 0 | 2 | X | null | X\uD83D\uDE42b
            masked emoji | a\uD83D\uDE42b | 1 | 1 | X | null | aXb
            only left | a\uD83D\uDE42b | 1 | 0 | X | null | aXX
            only right | a\uD83D\uDE42b | 0 | 1 | X | null | XXb
            exact coverage | a\uD83D\uDE42b | 2 | 1 | X | null | a\uD83D\uDE42b
            overlap | a\uD83D\uDE42b | 2 | 2 | X | null | a\uD83D\uDE42b
            left fully visible | a\uD83D\uDE42b | 3 | 0 | X | null | a\uD83D\uDE42b
            right fully visible | a\uD83D\uDE42b | 0 | 3 | X | null | a\uD83D\uDE42b
            one emoji | \uD83D\uDE42 | 0 | 0 | X | null | X
            combining mark | e\u0301b | 1 | 1 | X | null | eXb
            supplementary ends | \uD83D\uDE42a\uD83D\uDE42 | 1 | 1 | X | null | \uD83D\uDE42X\uD83D\uDE42
            multi-character replacement | a\uD83D\uDE42b | 0 | 0 | [] | null | [][][]
            supplementary replacement | a\uD83D\uDE42b | 1 | 1 | \uD83D\uDE42 | null | a\uD83D\uDE42b
            explicit width | a\uD83D\uDE42b | 1 | 1 | * | 4 | a****b
            zero width | a\uD83D\uDE42b | 1 | 1 | * | 0 | ab
            empty replacement | a\uD83D\uDE42b | 1 | 1 | '' | null | ab
            empty text | '' | 0 | 0 | X | null | ''
            ASCII control | abc | 1 | 1 | X | null | aXc
            """)
    void whenBlackeningTextThenDisclosureAndAutomaticWidthCountCodePoints(String name, String text, int left, int right,
            String replacement, Integer width, String expected) {
        val parameters = new ArrayList<>(
                List.of(Value.of(text), Value.of(left), Value.of(right), Value.of(replacement)));
        if (width != null) {
            parameters.add(Value.of(width));
        }
        assertThat(callBlacken(parameters.toArray(Value[]::new))).as(name).isEqualTo(Value.of(expected));
    }

    @Test
    @DisplayName("blacken defaults replace each Unicode code point")
    void whenBlackeningWithDefaultsThenEachCodePointIsReplaced() {
        assertThat(callBlacken(Value.of("a\uD83D\uDE42b"))).isEqualTo(Value.of("XXX"));
        assertThat(callBlacken(Value.of("a\uD83D\uDE42b"), Value.of(2))).isEqualTo(Value.of("a\uD83D\uDE42X"));
    }

    private static Value callBlacken(Value... parameters) {
        val broker = new DefaultFunctionBroker();
        broker.load(new FilterFunctionLibrary());
        return broker.evaluateFunction(new FunctionInvocation("filter.blacken", List.of(parameters)));
    }

    @Test
    void replaceNormalValueReturnsReplacement() {
        val result = FilterFunctionLibrary.replace(Value.NULL, Value.of(13));

        assertThat(result).isEqualTo(Value.of(13));
    }

    @Test
    void replaceErrorValuePreservesError() {
        val error  = Value.error("The ritual failed");
        val result = FilterFunctionLibrary.replace(error, Value.of("Safe"));

        assertThat(result).isEqualTo(error);
    }

    @Test
    void replaceUndefinedValueReturnsReplacement() {
        val result = FilterFunctionLibrary.replace(Value.UNDEFINED, Value.of("replacement"));

        assertThat(result).isEqualTo(Value.of("replacement"));
    }

    @Test
    void removeAnyValueReturnsUndefined() {
        val result = FilterFunctionLibrary.remove(Value.of("Elder Sign"));

        assertThat(result).isInstanceOf(UndefinedValue.class);
    }

    @Test
    void removeNullValueReturnsUndefined() {
        val result = FilterFunctionLibrary.remove(Value.NULL);

        assertThat(result).isInstanceOf(UndefinedValue.class);
    }

    @Test
    void removeErrorValueReturnsUndefined() {
        val result = FilterFunctionLibrary.remove(Value.error("error"));

        assertThat(result).isInstanceOf(UndefinedValue.class);
    }

    @Test
    @DisplayName("blacken keeps the whole text when a disclosure count exceeds the integer range")
    void blackenWhenDiscloseCountExceedsIntegerRangeThenTextIsUnchanged() {
        val beyondInteger = Value.of(new BigDecimal("4294967296"));

        assertThat(List.of(FilterFunctionLibrary.blacken(Value.of("secret"), beyondInteger),
                FilterFunctionLibrary.blacken(Value.of("secret"), Value.of(0), beyondInteger),
                FilterFunctionLibrary.blacken(Value.of("secret"), beyondInteger, beyondInteger)))
                .containsOnly(Value.of("secret"));
    }

    @Test
    void blackenWhenLengthExceedsMaximumThenError() {
        val parameters = new Value[] { Value.of("secret"), Value.of(0), Value.of(0), Value.of("X"),
                Value.of(1_000_000) };

        assertThat(FilterFunctionLibrary.blacken(parameters))
                .isEqualTo(Value.error(FilterFunctionLibrary.ERROR_BLACKEN_LENGTH_EXCEEDS_MAXIMUM
                        .formatted(FilterFunctionLibrary.MAX_BLACKEN_LENGTH)));
    }

    @Test
    void blackenWhenLargeUntrustedInputWithoutOverrideThenBounded() {
        val hugeSecret = "s".repeat(2_000_000);
        val parameters = new Value[] { Value.of(hugeSecret), Value.of(0), Value.of(0), Value.of("X") };

        assertThat(FilterFunctionLibrary.blacken(parameters))
                .isEqualTo(Value.error(FilterFunctionLibrary.ERROR_BLACKEN_LENGTH_EXCEEDS_MAXIMUM
                        .formatted(FilterFunctionLibrary.MAX_BLACKEN_LENGTH)));
    }

    @Test
    void blackenWhenLongReplacementAmplifiesOutputThenBounded() {
        val longReplacement = "X".repeat(2_000);
        val parameters      = new Value[] { Value.of("secret"), Value.of(0), Value.of(0), Value.of(longReplacement),
                Value.of(FilterFunctionLibrary.MAX_BLACKEN_LENGTH) };

        assertThat(FilterFunctionLibrary.blacken(parameters)).isInstanceOf(ErrorValue.class);
    }

}
