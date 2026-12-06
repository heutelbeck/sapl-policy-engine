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
package io.sapl.test;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.Value;
import io.sapl.compiler.util.LinearRegex;
import io.sapl.compiler.util.RegexRefusedException;
import io.sapl.compiler.util.RegexSearchFailedException;
import lombok.val;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static io.sapl.test.Matchers.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import org.junit.jupiter.api.DisplayName;

@DisplayName("Matchers tests")
class MatchersTests {

    @Test
    @DisplayName("when args with no matchers then creates empty parameters")
    void whenArgsWithNoMatchersThenCreatesEmptyParameters() {
        val parameters = args();

        assertThat(parameters).isInstanceOf(MockingFunctionBroker.ArgumentMatchers.class);
        assertThat(((MockingFunctionBroker.ArgumentMatchers) parameters).matchers()).isEmpty();
    }

    @Test
    @DisplayName("when args with multiple matchers then creates parameters with all matchers")
    void whenArgsWithMultipleMatchersThenCreatesParametersWithAllMatchers() {
        val parameters = args(any(), eq(Value.of("x")), anyText());

        assertThat(parameters).isInstanceOf(MockingFunctionBroker.ArgumentMatchers.class);
        val matchers = ((MockingFunctionBroker.ArgumentMatchers) parameters).matchers();
        assertThat(matchers).hasSize(3);
        assertThat(matchers.get(0)).isInstanceOf(MockingFunctionBroker.ArgumentMatcher.Any.class);
        assertThat(matchers.get(1)).isInstanceOf(MockingFunctionBroker.ArgumentMatcher.Exact.class);
        assertThat(matchers.get(2)).isInstanceOf(MockingFunctionBroker.ArgumentMatcher.Predicated.class);
    }

    @MethodSource("allValueTypes")
    @ParameterizedTest(name = "any() matches {0}")
    @DisplayName("when any then matches all value types")
    void whenAnyThenMatchesAllValueTypes(Value value) {
        assertThat(any().matches(value)).isTrue();
    }

    @Test
    @DisplayName("when any then has specificity zero")
    void whenAnyThenHasSpecificityZero() {
        assertThat(any().specificity()).isZero();
    }

    @Test
    @DisplayName("when eq with matching value then returns true")
    void whenEqWithMatchingValueThenReturnsTrue() {
        val value = Value.of("test");
        assertThat(eq(value).matches(Value.of("test"))).isTrue();
    }

    @Test
    @DisplayName("when eq with different value then returns false")
    void whenEqWithDifferentValueThenReturnsFalse() {
        val value = Value.of("test");
        assertThat(eq(value).matches(Value.of("different"))).isFalse();
    }

    @Test
    @DisplayName("when eq with different type then returns false")
    void whenEqWithDifferentTypeThenReturnsFalse() {
        val textValue   = Value.of("42");
        val numberValue = Value.of(42);
        assertThat(eq(textValue).matches(numberValue)).isFalse();
    }

    @Test
    @DisplayName("when eq then has specificity two")
    void whenEqThenHasSpecificityTwo() {
        assertThat(eq(Value.of("x")).specificity()).isEqualTo(2);
    }

    @MethodSource("equalValuePairs")
    @ParameterizedTest(name = "eq({0}) matches {1}")
    @DisplayName("when eq with equal values then matches")
    void whenEqWithEqualValuesThenMatches(Value expected, Value actual) {
        assertThat(eq(expected).matches(actual)).isTrue();
    }

    @Test
    @DisplayName("when matching with satisfied predicate then returns true")
    void whenMatchingWithSatisfiedPredicateThenReturnsTrue() {
        val matcher = matching(v -> v.equals(Value.of("target")));
        assertThat(matcher.matches(Value.of("target"))).isTrue();
    }

    @Test
    @DisplayName("when matching with unsatisfied predicate then returns false")
    void whenMatchingWithUnsatisfiedPredicateThenReturnsFalse() {
        val matcher = matching(v -> v.equals(Value.of("target")));
        assertThat(matcher.matches(Value.of("other"))).isFalse();
    }

    @Test
    @DisplayName("when matching then has specificity one")
    void whenMatchingThenHasSpecificityOne() {
        assertThat(matching(v -> true).specificity()).isEqualTo(1);
    }

    @Test
    @DisplayName("when any text then matches only text values")
    void whenAnyTextThenMatchesOnlyTextValues() {
        assertThat(anyText().matches(Value.of("hello"))).isTrue();
        assertThat(anyText().matches(Value.of(""))).isTrue();
        assertThat(anyText().matches(Value.of(42))).isFalse();
        assertThat(anyText().matches(Value.TRUE)).isFalse();
    }

    @Test
    @DisplayName("when any number then matches only number values")
    void whenAnyNumberThenMatchesOnlyNumberValues() {
        assertThat(anyNumber().matches(Value.of(42))).isTrue();
        assertThat(anyNumber().matches(Value.of(0))).isTrue();
        assertThat(anyNumber().matches(Value.of(-100))).isTrue();
        assertThat(anyNumber().matches(Value.of("42"))).isFalse();
        assertThat(anyNumber().matches(Value.TRUE)).isFalse();
    }

    @Test
    @DisplayName("when any boolean then matches only boolean values")
    void whenAnyBooleanThenMatchesOnlyBooleanValues() {
        assertThat(anyBoolean().matches(Value.TRUE)).isTrue();
        assertThat(anyBoolean().matches(Value.FALSE)).isTrue();
        assertThat(anyBoolean().matches(Value.of("true"))).isFalse();
        assertThat(anyBoolean().matches(Value.of(1))).isFalse();
    }

    @Test
    @DisplayName("when any object then matches only object values")
    void whenAnyObjectThenMatchesOnlyObjectValues() {
        assertThat(anyObject().matches(Value.of("{\"key\":\"value\"}"))).isFalse(); // This is text
        assertThat(anyObject().matches(Value.of("text"))).isFalse();
        assertThat(anyObject().matches(Value.of(42))).isFalse();
    }

    @Test
    @DisplayName("when any array then matches only array values")
    void whenAnyArrayThenMatchesOnlyArrayValues() {
        assertThat(anyArray().matches(Value.of("[1,2,3]"))).isFalse(); // This is text
        assertThat(anyArray().matches(Value.of("text"))).isFalse();
        assertThat(anyArray().matches(Value.of(42))).isFalse();
    }

    @MethodSource("typeMatcherSpecificities")
    @ParameterizedTest(name = "{0} has specificity 1")
    @DisplayName("when type matcher then has specificity one")
    void whenTypeMatcherThenHasSpecificityOne(MockingFunctionBroker.ArgumentMatcher matcher) {
        assertThat(matcher.specificity()).isEqualTo(1);
    }

    @Test
    @DisplayName("when text containing then matches text with substring")
    void whenTextContainingThenMatchesTextWithSubstring() {
        val matcher = textContaining("admin");

        assertThat(matcher.matches(Value.of("admin"))).isTrue();
        assertThat(matcher.matches(Value.of("super-admin-user"))).isTrue();
        assertThat(matcher.matches(Value.of("ADMIN"))).isFalse(); // Case sensitive
        assertThat(matcher.matches(Value.of("user"))).isFalse();
        assertThat(matcher.matches(Value.of(42))).isFalse();
    }

    @Test
    @DisplayName("when text containing empty string then matches all text")
    void whenTextContainingEmptyStringThenMatchesAllText() {
        val matcher = textContaining("");

        assertThat(matcher.matches(Value.of("anything"))).isTrue();
        assertThat(matcher.matches(Value.of(""))).isTrue();
    }

    @ParameterizedTest
    @DisplayName("when text matching email pattern then matches emails")
    @ValueSource(strings = { "user@example.com", "admin@test.org", "x@y.z" })
    void whenTextMatchingEmailPatternThenMatchesEmails(String email) {
        val emailPattern = ".*@.*\\..*";
        assertThat(textMatching(emailPattern).matches(Value.of(email))).isTrue();
    }

    @ParameterizedTest
    @DisplayName("when text matching email pattern then rejects non emails")
    @ValueSource(strings = { "not-an-email", "missing@domain", "@invalid.com" })
    void whenTextMatchingEmailPatternThenRejectsNonEmails(String notEmail) {
        val emailPattern = ".+@.+\\..+";
        assertThat(textMatching(emailPattern).matches(Value.of(notEmail))).isFalse();
    }

    @Test
    @DisplayName("when text matching then does not match non text values")
    void whenTextMatchingThenDoesNotMatchNonTextValues() {
        val matcher = textMatching(".*");
        assertThat(matcher.matches(Value.of(42))).isFalse();
        assertThat(matcher.matches(Value.TRUE)).isFalse();
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("textMatching matches like the =~ operator of policies, in the syntax of the regex crate against the whole text")
    void whenTextMatchingThenMatchesLikePolicies(String description, String regex, String text, boolean matches) {
        assertThat(textMatching(regex).matches(Value.of(text))).isEqualTo(matches);
    }

    static Stream<Arguments> whenTextMatchingThenMatchesLikePolicies() {
        return Stream.of(arguments("a part of the text does not match", "admin", "administrator", false),
                arguments("the whole text matches", "admin.*", "administrator", true),
                arguments("case folding follows Unicode", "(?i)\u00e9", "\u00c9", true),
                arguments("a named group in Python syntax", "(?P<word>[a-z]+)", "cthulhu", true),
                arguments("word characters follow Unicode", "\\w+", "caf\u00e9", true));
    }

    @Test
    @DisplayName("textMatching matches a text beyond the text limit of policies")
    void whenTextIsBeyondTheTextLimitOfPoliciesThenTextMatchingStillMatches() {
        val text = Value.of("a".repeat(LinearRegex.DEFAULT_MAX_TEXT_BYTES + 1));
        assertThat(List.of(textMatching("a+").matches(text), textMatching("b+").matches(text))).containsExactly(true,
                false);
    }

    @Test
    @DisplayName("textMatching fails on a text the regex engine cannot search instead of reporting a non-match")
    void whenTextCannotBeSearchedThenTextMatchingFails() {
        val matcher      = textMatching(".*");
        val unsearchable = Value.of("a\uD800");
        assertThatThrownBy(() -> matcher.matches(unsearchable)).isInstanceOf(RegexSearchFailedException.class);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("textMatching refuses a regex that policies refuse when the matcher is created")
    void whenTextMatchingWithRegexRefusedByPoliciesThenThrows(String description, String regex) {
        assertThatThrownBy(() -> textMatching(regex)).isInstanceOf(RegexRefusedException.class);
    }

    static Stream<Arguments> whenTextMatchingWithRegexRefusedByPoliciesThenThrows() {
        return Stream.of(arguments("a look-ahead", "^(?=.*[0-9]).{8,}$"), arguments("a backreference", "(a)\\1"),
                arguments("an unclosed group", "(abc"),
                arguments("a program too large to compile", "(?:(?:a{1000}){1000}){1000}"));
    }

    @Test
    @DisplayName("when greater than then matches larger numbers")
    void whenGreaterThanThenMatchesLargerNumbers() {
        val matcher = greaterThan(10);

        assertThat(matcher.matches(Value.of(11))).isTrue();
        assertThat(matcher.matches(Value.of(100))).isTrue();
        assertThat(matcher.matches(Value.of(10))).isFalse();
        assertThat(matcher.matches(Value.of(9))).isFalse();
        assertThat(matcher.matches(Value.of(-5))).isFalse();
    }

    @Test
    @DisplayName("when greater than with negative threshold then works correctly")
    void whenGreaterThanWithNegativeThresholdThenWorksCorrectly() {
        val matcher = greaterThan(-5);

        assertThat(matcher.matches(Value.of(-4))).isTrue();
        assertThat(matcher.matches(Value.of(0))).isTrue();
        assertThat(matcher.matches(Value.of(-5))).isFalse();
        assertThat(matcher.matches(Value.of(-10))).isFalse();
    }

    @Test
    @DisplayName("when greater than then does not match non numbers")
    void whenGreaterThanThenDoesNotMatchNonNumbers() {
        val matcher = greaterThan(0);
        assertThat(matcher.matches(Value.of("100"))).isFalse();
        assertThat(matcher.matches(Value.TRUE)).isFalse();
    }

    @Test
    @DisplayName("when less than then matches smaller numbers")
    void whenLessThanThenMatchesSmallerNumbers() {
        val matcher = lessThan(10);

        assertThat(matcher.matches(Value.of(9))).isTrue();
        assertThat(matcher.matches(Value.of(0))).isTrue();
        assertThat(matcher.matches(Value.of(-100))).isTrue();
        assertThat(matcher.matches(Value.of(10))).isFalse();
        assertThat(matcher.matches(Value.of(11))).isFalse();
    }

    @Test
    @DisplayName("when less than then does not match non numbers")
    void whenLessThanThenDoesNotMatchNonNumbers() {
        val matcher = lessThan(100);
        assertThat(matcher.matches(Value.of("5"))).isFalse();
        assertThat(matcher.matches(Value.FALSE)).isFalse();
    }

    @Test
    @DisplayName("when comparing specificities then exact is higher than predicate")
    void whenComparingSpecificitiesThenExactIsHigherThanPredicate() {
        assertThat(eq(Value.of("x")).specificity()).isGreaterThan(anyText().specificity());
    }

    @Test
    @DisplayName("when comparing specificities then predicate is higher than any")
    void whenComparingSpecificitiesThenPredicateIsHigherThanAny() {
        assertThat(anyText().specificity()).isGreaterThan(any().specificity());
    }

    @Test
    @DisplayName("when comparing specificities then order is exact predicate any")
    void whenComparingSpecificitiesThenOrderIsExactPredicateAny() {
        val exactSpecificity     = eq(Value.of("x")).specificity();
        val predicateSpecificity = matching(v -> true).specificity();
        val anySpecificity       = any().specificity();

        assertThat(exactSpecificity).isGreaterThan(predicateSpecificity);
        assertThat(predicateSpecificity).isGreaterThan(anySpecificity);
    }

    @Test
    @DisplayName("when argument matchers created with of then contains matchers")
    void whenArgumentMatchersCreatedWithOfThenContainsMatchers() {
        val matchers = MockingFunctionBroker.ArgumentMatchers.of(any(), eq(Value.of("x")));

        assertThat(matchers.matchers()).hasSize(2);
    }

    @Test
    @DisplayName("when argument matchers created with list then contains matchers")
    void whenArgumentMatchersCreatedWithListThenContainsMatchers() {
        val matcherList = List.of(any(), eq(Value.of("x")));
        val matchers    = MockingFunctionBroker.ArgumentMatchers.of(matcherList);

        assertThat(matchers.matchers()).hasSize(2);
    }

    @Test
    @DisplayName("when argument matchers matchers list then is immutable")
    void whenArgumentMatchersMatchersListThenIsImmutable() {
        val matchers = MockingFunctionBroker.ArgumentMatchers.of(any());
        val list     = matchers.matchers();

        assertThat(list).isUnmodifiable();
    }

    @Test
    @DisplayName("when is null then matches null value")
    void whenIsNullThenMatchesNullValue() {
        assertThat(isNull().matches(Value.NULL)).isTrue();
    }

    @Test
    @DisplayName("when is null then does not match non null values")
    void whenIsNullThenDoesNotMatchNonNullValues() {
        assertThat(isNull().matches(Value.of("text"))).isFalse();
        assertThat(isNull().matches(Value.of(0))).isFalse();
        assertThat(isNull().matches(Value.TRUE)).isFalse();
    }

    @Test
    @DisplayName("when not then negates matcher")
    void whenNotThenNegatesMatcher() {
        val notText = not(anyText());

        assertThat(notText.matches(Value.of("text"))).isFalse();
        assertThat(notText.matches(Value.of(42))).isTrue();
        assertThat(notText.matches(Value.TRUE)).isTrue();
    }

    @Test
    @DisplayName("when all of then requires all matchers to match")
    void whenAllOfThenRequiresAllMatchersToMatch() {
        val matcher = allOf(anyNumber(), greaterThan(5), lessThan(10));

        assertThat(matcher.matches(Value.of(7))).isTrue();
        assertThat(matcher.matches(Value.of(5))).isFalse();
        assertThat(matcher.matches(Value.of(10))).isFalse();
        assertThat(matcher.matches(Value.of("7"))).isFalse();
    }

    @Test
    @DisplayName("when any of then requires at least one matcher to match")
    void whenAnyOfThenRequiresAtLeastOneMatcherToMatch() {
        val matcher = anyOf(eq(Value.of("a")), eq(Value.of("b")), eq(Value.of("c")));

        assertThat(matcher.matches(Value.of("a"))).isTrue();
        assertThat(matcher.matches(Value.of("b"))).isTrue();
        assertThat(matcher.matches(Value.of("c"))).isTrue();
        assertThat(matcher.matches(Value.of("d"))).isFalse();
    }

    @Test
    @DisplayName("when all of with empty matchers then matches everything")
    void whenAllOfWithEmptyMatchersThenMatchesEverything() {
        val matcher = allOf();
        assertThat(matcher.matches(Value.of("anything"))).isTrue();
    }

    @Test
    @DisplayName("when any of with empty matchers then matches nothing")
    void whenAnyOfWithEmptyMatchersThenMatchesNothing() {
        val matcher = anyOf();
        assertThat(matcher.matches(Value.of("anything"))).isFalse();
    }

    @Test
    @DisplayName("when text containing ignore case then matches case insensitive")
    void whenTextContainingIgnoreCaseThenMatchesCaseInsensitive() {
        val matcher = textContainingIgnoreCase("admin");

        assertThat(matcher.matches(Value.of("admin"))).isTrue();
        assertThat(matcher.matches(Value.of("ADMIN"))).isTrue();
        assertThat(matcher.matches(Value.of("Super-Admin-User"))).isTrue();
        assertThat(matcher.matches(Value.of("user"))).isFalse();
    }

    @Test
    @DisplayName("when text starting with then matches prefix")
    void whenTextStartingWithThenMatchesPrefix() {
        val matcher = textStartingWith("Hello");

        assertThat(matcher.matches(Value.of("Hello World"))).isTrue();
        assertThat(matcher.matches(Value.of("Hello"))).isTrue();
        assertThat(matcher.matches(Value.of("hello World"))).isFalse();
        assertThat(matcher.matches(Value.of("Say Hello"))).isFalse();
    }

    @Test
    @DisplayName("when text starting with ignore case then matches case insensitive")
    void whenTextStartingWithIgnoreCaseThenMatchesCaseInsensitive() {
        val matcher = textStartingWithIgnoreCase("hello");

        assertThat(matcher.matches(Value.of("Hello World"))).isTrue();
        assertThat(matcher.matches(Value.of("HELLO"))).isTrue();
        assertThat(matcher.matches(Value.of("hello"))).isTrue();
        assertThat(matcher.matches(Value.of("Say Hello"))).isFalse();
    }

    @Test
    @DisplayName("when text ending with then matches suffix")
    void whenTextEndingWithThenMatchesSuffix() {
        val matcher = textEndingWith(".txt");

        assertThat(matcher.matches(Value.of("file.txt"))).isTrue();
        assertThat(matcher.matches(Value.of(".txt"))).isTrue();
        assertThat(matcher.matches(Value.of("file.TXT"))).isFalse();
        assertThat(matcher.matches(Value.of("file.txt.bak"))).isFalse();
    }

    @Test
    @DisplayName("when text ending with ignore case then matches case insensitive")
    void whenTextEndingWithIgnoreCaseThenMatchesCaseInsensitive() {
        val matcher = textEndingWithIgnoreCase(".txt");

        assertThat(matcher.matches(Value.of("file.txt"))).isTrue();
        assertThat(matcher.matches(Value.of("file.TXT"))).isTrue();
        assertThat(matcher.matches(Value.of("FILE.Txt"))).isTrue();
    }

    @Test
    @DisplayName("when text equals ignore case then matches case insensitive")
    void whenTextEqualsIgnoreCaseThenMatchesCaseInsensitive() {
        val matcher = textEqualsIgnoreCase("Hello");

        assertThat(matcher.matches(Value.of("Hello"))).isTrue();
        assertThat(matcher.matches(Value.of("hello"))).isTrue();
        assertThat(matcher.matches(Value.of("HELLO"))).isTrue();
        assertThat(matcher.matches(Value.of("Hello "))).isFalse();
    }

    @Test
    @DisplayName("when text is empty then matches empty string")
    void whenTextIsEmptyThenMatchesEmptyString() {
        assertThat(textIsEmpty().matches(Value.of(""))).isTrue();
        assertThat(textIsEmpty().matches(Value.of(" "))).isFalse();
        assertThat(textIsEmpty().matches(Value.of("text"))).isFalse();
    }

    @Test
    @DisplayName("when text is blank then matches blank strings")
    void whenTextIsBlankThenMatchesBlankStrings() {
        assertThat(textIsBlank().matches(Value.of(""))).isTrue();
        assertThat(textIsBlank().matches(Value.of(" "))).isTrue();
        assertThat(textIsBlank().matches(Value.of("  \t\n  "))).isTrue();
        assertThat(textIsBlank().matches(Value.of("text"))).isFalse();
    }

    @Test
    @DisplayName("when text has length then matches exact length")
    void whenTextHasLengthThenMatchesExactLength() {
        val matcher = textHasLength(5);

        assertThat(matcher.matches(Value.of("hello"))).isTrue();
        assertThat(matcher.matches(Value.of("12345"))).isTrue();
        assertThat(matcher.matches(Value.of("hi"))).isFalse();
        assertThat(matcher.matches(Value.of("toolong"))).isFalse();
    }

    @Test
    @DisplayName("when text contains in order then matches substrings in order")
    void whenTextContainsInOrderThenMatchesSubstringsInOrder() {
        val matcher = textContainsInOrder("Hello", "World", "!");

        assertThat(matcher.matches(Value.of("Hello World!"))).isTrue();
        assertThat(matcher.matches(Value.of("Hello beautiful World!"))).isTrue();
        assertThat(matcher.matches(Value.of("World Hello!"))).isFalse();
        assertThat(matcher.matches(Value.of("Hello World"))).isFalse();
    }

    @Test
    @DisplayName("when text equals compressing whitespace then normalizes whitespace")
    void whenTextEqualsCompressingWhitespaceThenNormalizesWhitespace() {
        val matcher = textEqualsCompressingWhitespace("Hello World");

        assertThat(matcher.matches(Value.of("Hello World"))).isTrue();
        assertThat(matcher.matches(Value.of("  Hello   World  "))).isTrue();
        assertThat(matcher.matches(Value.of("Hello\t\nWorld"))).isTrue();
        assertThat(matcher.matches(Value.of("HelloWorld"))).isFalse();
    }

    @Test
    @DisplayName("when number equal to long then matches exact value")
    void whenNumberEqualToLongThenMatchesExactValue() {
        assertThat(numberEqualTo(42L).matches(Value.of(42))).isTrue();
        assertThat(numberEqualTo(42L).matches(Value.of(43))).isFalse();
    }

    @Test
    @DisplayName("when number equal to double then matches exact value")
    void whenNumberEqualToDoubleThenMatchesExactValue() {
        assertThat(numberEqualTo(3.41).matches(Value.of(3.41))).isTrue();
        assertThat(numberEqualTo(3.41).matches(Value.of(3.15))).isFalse();
    }

    @Test
    @DisplayName("when number equal to big decimal then matches exact value")
    void whenNumberEqualToBigDecimalThenMatchesExactValue() {
        assertThat(numberEqualTo(new BigDecimal("123.456")).matches(Value.of(123.456))).isTrue();
    }

    @Test
    @DisplayName("when greater than double then matches larger numbers")
    void whenGreaterThanDoubleThenMatchesLargerNumbers() {
        assertThat(greaterThan(3.1).matches(Value.of(3.15))).isTrue();
        assertThat(greaterThan(3.41).matches(Value.of(3.41))).isFalse();
        assertThat(greaterThan(3.41).matches(Value.of(3.13))).isFalse();
    }

    @Test
    @DisplayName("when greater than or equal to then matches equal or larger")
    void whenGreaterThanOrEqualToThenMatchesEqualOrLarger() {
        assertThat(greaterThanOrEqualTo(10L).matches(Value.of(10))).isTrue();
        assertThat(greaterThanOrEqualTo(10L).matches(Value.of(11))).isTrue();
        assertThat(greaterThanOrEqualTo(10L).matches(Value.of(9))).isFalse();
    }

    @Test
    @DisplayName("when less than double then matches smaller numbers")
    void whenLessThanDoubleThenMatchesSmallerNumbers() {
        assertThat(lessThan(3.41).matches(Value.of(3.13))).isTrue();
        assertThat(lessThan(3.41).matches(Value.of(3.41))).isFalse();
        assertThat(lessThan(3.41).matches(Value.of(3.42))).isFalse();
    }

    @Test
    @DisplayName("when less than or equal to then matches equal or smaller")
    void whenLessThanOrEqualToThenMatchesEqualOrSmaller() {
        assertThat(lessThanOrEqualTo(10L).matches(Value.of(10))).isTrue();
        assertThat(lessThanOrEqualTo(10L).matches(Value.of(9))).isTrue();
        assertThat(lessThanOrEqualTo(10L).matches(Value.of(11))).isFalse();
    }

    @Test
    @DisplayName("when between long then matches values in range")
    void whenBetweenLongThenMatchesValuesInRange() {
        val matcher = between(5L, 10L);

        assertThat(matcher.matches(Value.of(5))).isTrue();
        assertThat(matcher.matches(Value.of(7))).isTrue();
        assertThat(matcher.matches(Value.of(10))).isTrue();
        assertThat(matcher.matches(Value.of(4))).isFalse();
        assertThat(matcher.matches(Value.of(11))).isFalse();
    }

    @Test
    @DisplayName("when between double then matches values in range")
    void whenBetweenDoubleThenMatchesValuesInRange() {
        val matcher = between(0.0, 1.0);

        assertThat(matcher.matches(Value.of(0.0))).isTrue();
        assertThat(matcher.matches(Value.of(0.5))).isTrue();
        assertThat(matcher.matches(Value.of(1.0))).isTrue();
        assertThat(matcher.matches(Value.of(-0.1))).isFalse();
        assertThat(matcher.matches(Value.of(1.1))).isFalse();
    }

    @Test
    @DisplayName("long number matchers compare exactly and do not truncate fractional arguments")
    void whenLongNumberMatchersGivenFractionalArgumentThenComparesExactlyWithoutTruncation() {
        assertThat(numberEqualTo(2L).matches(Value.of(2.9))).isFalse();
        assertThat(numberEqualTo(2L).matches(Value.of(2.0))).isTrue();
        assertThat(greaterThan(2L).matches(Value.of(2.9))).isTrue();
        assertThat(greaterThan(3L).matches(Value.of(2.9))).isFalse();
        assertThat(lessThan(3L).matches(Value.of(2.9))).isTrue();
        assertThat(lessThan(2L).matches(Value.of(2.9))).isFalse();
        assertThat(greaterThanOrEqualTo(3L).matches(Value.of(2.9))).isFalse();
        assertThat(lessThanOrEqualTo(2L).matches(Value.of(2.9))).isFalse();
        assertThat(between(10L, 10L).matches(Value.of(10.9))).isFalse();
        assertThat(between(10L, 11L).matches(Value.of(10.9))).isTrue();
    }

    @Test
    @DisplayName("when close to then matches within delta")
    void whenCloseToThenMatchesWithinDelta() {
        val matcher = closeTo(10.0, 0.1);

        assertThat(matcher.matches(Value.of(10.0))).isTrue();
        assertThat(matcher.matches(Value.of(10.05))).isTrue();
        assertThat(matcher.matches(Value.of(9.95))).isTrue();
        assertThat(matcher.matches(Value.of(10.2))).isFalse();
        assertThat(matcher.matches(Value.of(9.8))).isFalse();
    }

    @Test
    @DisplayName("when boolean equal to then matches exact value")
    void whenBooleanEqualToThenMatchesExactValue() {
        assertThat(booleanEqualTo(true).matches(Value.TRUE)).isTrue();
        assertThat(booleanEqualTo(true).matches(Value.FALSE)).isFalse();
        assertThat(booleanEqualTo(false).matches(Value.FALSE)).isTrue();
        assertThat(booleanEqualTo(false).matches(Value.TRUE)).isFalse();
    }

    @Test
    @DisplayName("when boolean equal to then does not match non booleans")
    void whenBooleanEqualToThenDoesNotMatchNonBooleans() {
        assertThat(booleanEqualTo(true).matches(Value.of("true"))).isFalse();
        assertThat(booleanEqualTo(true).matches(Value.of(1))).isFalse();
    }

    @Test
    @DisplayName("when object containing key then matches objects with key")
    void whenObjectContainingKeyThenMatchesObjectsWithKey() {
        val obj = Value.ofObject(Map.of("name", Value.of("Alice"), "age", Value.of(30)));

        assertThat(objectContainingKey("name").matches(obj)).isTrue();
        assertThat(objectContainingKey("age").matches(obj)).isTrue();
        assertThat(objectContainingKey("email").matches(obj)).isFalse();
    }

    @Test
    @DisplayName("when object containing key then does not match non objects")
    void whenObjectContainingKeyThenDoesNotMatchNonObjects() {
        assertThat(objectContainingKey("key").matches(Value.of("text"))).isFalse();
        assertThat(objectContainingKey("key").matches(Value.of(42))).isFalse();
    }

    @Test
    @DisplayName("when object containing key with matcher then matches key and value")
    void whenObjectContainingKeyWithMatcherThenMatchesKeyAndValue() {
        val obj = Value.ofObject(Map.of("name", Value.of("Alice"), "age", Value.of(30)));

        assertThat(objectContainingKey("name", eq(Value.of("Alice"))).matches(obj)).isTrue();
        assertThat(objectContainingKey("name", eq(Value.of("Bob"))).matches(obj)).isFalse();
        assertThat(objectContainingKey("age", greaterThan(25L)).matches(obj)).isTrue();
        assertThat(objectContainingKey("age", greaterThan(35L)).matches(obj)).isFalse();
    }

    @Test
    @DisplayName("when object containing keys then matches objects with all keys")
    void whenObjectContainingKeysThenMatchesObjectsWithAllKeys() {
        val obj = Value.ofObject(Map.of("a", Value.of(1), "b", Value.of(2), "c", Value.of(3)));

        assertThat(objectContainingKeys("a", "b").matches(obj)).isTrue();
        assertThat(objectContainingKeys("a", "b", "c").matches(obj)).isTrue();
        assertThat(objectContainingKeys("a", "d").matches(obj)).isFalse();
    }

    @Test
    @DisplayName("when object is empty then matches empty objects")
    void whenObjectIsEmptyThenMatchesEmptyObjects() {
        val emptyObj = Value.ofObject(Map.of());
        val nonEmpty = Value.ofObject(Map.of("key", Value.of("value")));

        assertThat(objectIsEmpty().matches(emptyObj)).isTrue();
        assertThat(objectIsEmpty().matches(nonEmpty)).isFalse();
    }

    @Test
    @DisplayName("when array containing then matches arrays with matching element")
    void whenArrayContainingThenMatchesArraysWithMatchingElement() {
        val arr = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).add(Value.of(3)).build();

        assertThat(arrayContaining(eq(Value.of(2))).matches(arr)).isTrue();
        assertThat(arrayContaining(greaterThan(2L)).matches(arr)).isTrue();
        assertThat(arrayContaining(eq(Value.of(5))).matches(arr)).isFalse();
    }

    @Test
    @DisplayName("when array containing then does not match non arrays")
    void whenArrayContainingThenDoesNotMatchNonArrays() {
        assertThat(arrayContaining(any()).matches(Value.of("text"))).isFalse();
        assertThat(arrayContaining(any()).matches(Value.of(42))).isFalse();
    }

    @Test
    @DisplayName("when array containing all then requires all matchers to find distinct elements")
    void whenArrayContainingAllThenRequiresAllMatchersToFindDistinctElements() {
        val arr = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).add(Value.of(3)).build();

        assertThat(arrayContainingAll(eq(Value.of(1)), eq(Value.of(3))).matches(arr)).isTrue();
        assertThat(arrayContainingAll(eq(Value.of(1)), eq(Value.of(1))).matches(arr)).isFalse(); // Only one "1"
        assertThat(arrayContainingAll(eq(Value.of(1)), eq(Value.of(5))).matches(arr)).isFalse();
    }

    @Test
    @DisplayName("when array every item then requires all elements to match")
    void whenArrayEveryItemThenRequiresAllElementsToMatch() {
        val numbers = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).add(Value.of(3)).build();
        val mixed   = ArrayValue.builder().add(Value.of(1)).add(Value.of("two")).build();

        assertThat(arrayEveryItem(anyNumber()).matches(numbers)).isTrue();
        assertThat(arrayEveryItem(anyNumber()).matches(mixed)).isFalse();
        assertThat(arrayEveryItem(greaterThan(0L)).matches(numbers)).isTrue();
    }

    @Test
    @DisplayName("when array contains exactly then matches exact order and content")
    void whenArrayContainsExactlyThenMatchesExactOrderAndContent() {
        val arr = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).add(Value.of(3)).build();

        assertThat(arrayContainsExactly(Value.of(1), Value.of(2), Value.of(3)).matches(arr)).isTrue();
        assertThat(arrayContainsExactly(Value.of(3), Value.of(2), Value.of(1)).matches(arr)).isFalse();
        assertThat(arrayContainsExactly(Value.of(1), Value.of(2)).matches(arr)).isFalse();
    }

    @Test
    @DisplayName("when array contains exactly in any order then matches content regardless of order")
    void whenArrayContainsExactlyInAnyOrderThenMatchesContentRegardlessOfOrder() {
        val arr = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).add(Value.of(3)).build();

        assertThat(arrayContainsExactlyInAnyOrder(Value.of(1), Value.of(2), Value.of(3)).matches(arr)).isTrue();
        assertThat(arrayContainsExactlyInAnyOrder(Value.of(3), Value.of(1), Value.of(2)).matches(arr)).isTrue();
        assertThat(arrayContainsExactlyInAnyOrder(Value.of(1), Value.of(2)).matches(arr)).isFalse();
        assertThat(arrayContainsExactlyInAnyOrder(Value.of(1), Value.of(2), Value.of(4)).matches(arr)).isFalse();
    }

    @Test
    @DisplayName("when array is empty then matches empty arrays")
    void whenArrayIsEmptyThenMatchesEmptyArrays() {
        val emptyArr = ArrayValue.builder().build();
        val nonEmpty = ArrayValue.builder().add(Value.of(1)).build();

        assertThat(arrayIsEmpty().matches(emptyArr)).isTrue();
        assertThat(arrayIsEmpty().matches(nonEmpty)).isFalse();
    }

    @Test
    @DisplayName("when array has size then matches exact size")
    void whenArrayHasSizeThenMatchesExactSize() {
        val arr = ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).add(Value.of(3)).build();

        assertThat(arrayHasSize(3).matches(arr)).isTrue();
        assertThat(arrayHasSize(2).matches(arr)).isFalse();
        assertThat(arrayHasSize(4).matches(arr)).isFalse();
    }

    static Stream<Value> allValueTypes() {
        return Stream.of(Value.of("text"), Value.of(42), Value.of(3.41), Value.TRUE, Value.FALSE, Value.NULL,
                Value.UNDEFINED);
    }

    static Stream<Arguments> equalValuePairs() {
        return Stream.of(arguments(Value.of("hello"), Value.of("hello")), arguments(Value.of(42), Value.of(42)),
                arguments(Value.of(3.41), Value.of(3.41)), arguments(Value.TRUE, Value.TRUE),
                arguments(Value.FALSE, Value.FALSE), arguments(Value.NULL, Value.NULL));
    }

    static Stream<MockingFunctionBroker.ArgumentMatcher> typeMatcherSpecificities() {
        return Stream.of(anyText(), anyNumber(), anyBoolean(), anyObject(), anyArray(), textContaining("x"),
                textMatching(".*"), greaterThan(0), lessThan(0));
    }
}
