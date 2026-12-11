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

import io.sapl.api.model.Value;
import io.sapl.compiler.util.LinearRegex;
import io.sapl.compiler.util.RegexRefusedException;
import io.sapl.compiler.util.RegexSearchFailedException;
import lombok.val;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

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

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("when matcher accepts value then matches")
    void whenMatcherAcceptsValueThenMatches(String description, MockingFunctionBroker.ArgumentMatcher matcher,
            Value value) {
        assertThat(matcher.matches(value)).isTrue();
    }

    static Stream<Arguments> whenMatcherAcceptsValueThenMatches() {
        val person  = person();
        val letters = letters();
        val numbers = oneTwoThree();
        return Stream.of(arguments("any() matches text", any(), Value.of("text")),
                arguments("any() matches 42", any(), Value.of(42)),
                arguments("any() matches 3.41", any(), Value.of(3.41)),
                arguments("any() matches true", any(), Value.TRUE),
                arguments("any() matches false", any(), Value.FALSE),
                arguments("any() matches null", any(), Value.NULL),
                arguments("any() matches undefined", any(), Value.UNDEFINED),
                arguments("eq(test) matches test", eq(Value.of("test")), Value.of("test")),
                arguments("eq(hello) matches hello", eq(Value.of("hello")), Value.of("hello")),
                arguments("eq(42) matches 42", eq(Value.of(42)), Value.of(42)),
                arguments("eq(3.41) matches 3.41", eq(Value.of(3.41)), Value.of(3.41)),
                arguments("eq(true) matches true", eq(Value.TRUE), Value.TRUE),
                arguments("eq(false) matches false", eq(Value.FALSE), Value.FALSE),
                arguments("eq(null) matches null", eq(Value.NULL), Value.NULL),
                arguments("matching(target) matches target", matching(v -> v.equals(Value.of("target"))),
                        Value.of("target")),
                arguments("anyText() matches hello", anyText(), Value.of("hello")),
                arguments("anyText() matches empty text", anyText(), Value.of("")),
                arguments("anyNumber() matches 42", anyNumber(), Value.of(42)),
                arguments("anyNumber() matches 0", anyNumber(), Value.of(0)),
                arguments("anyNumber() matches -100", anyNumber(), Value.of(-100)),
                arguments("anyBoolean() matches true", anyBoolean(), Value.TRUE),
                arguments("anyBoolean() matches false", anyBoolean(), Value.FALSE),
                arguments("anyObject() matches an object", anyObject(), person),
                arguments("anyArray() matches an array", anyArray(), numbers),
                arguments("textContaining(admin) matches admin", textContaining("admin"), Value.of("admin")),
                arguments("textContaining(admin) matches super-admin-user", textContaining("admin"),
                        Value.of("super-admin-user")),
                arguments("textContaining(empty) matches anything", textContaining(""), Value.of("anything")),
                arguments("textContaining(empty) matches empty text", textContaining(""), Value.of("")),
                arguments("textMatching(email) matches user@example.com", textMatching(".*@.*\\..*"),
                        Value.of("user@example.com")),
                arguments("textMatching(email) matches admin@test.org", textMatching(".*@.*\\..*"),
                        Value.of("admin@test.org")),
                arguments("textMatching(email) matches x@y.z", textMatching(".*@.*\\..*"), Value.of("x@y.z")),
                arguments("greaterThan(10) matches 11", greaterThan(10), Value.of(11)),
                arguments("greaterThan(10) matches 100", greaterThan(10), Value.of(100)),
                arguments("greaterThan(-5) matches -4", greaterThan(-5), Value.of(-4)),
                arguments("greaterThan(-5) matches 0", greaterThan(-5), Value.of(0)),
                arguments("lessThan(10) matches 9", lessThan(10), Value.of(9)),
                arguments("lessThan(10) matches 0", lessThan(10), Value.of(0)),
                arguments("lessThan(10) matches -100", lessThan(10), Value.of(-100)),
                arguments("isNull() matches null", isNull(), Value.NULL),
                arguments("not(anyText()) matches 42", not(anyText()), Value.of(42)),
                arguments("not(anyText()) matches true", not(anyText()), Value.TRUE),
                arguments("allOf(number, above 5, below 10) matches 7",
                        allOf(anyNumber(), greaterThan(5), lessThan(10)), Value.of(7)),
                arguments("anyOf(a, b, c) matches a", anyOf(eq(Value.of("a")), eq(Value.of("b")), eq(Value.of("c"))),
                        Value.of("a")),
                arguments("anyOf(a, b, c) matches b", anyOf(eq(Value.of("a")), eq(Value.of("b")), eq(Value.of("c"))),
                        Value.of("b")),
                arguments("anyOf(a, b, c) matches c", anyOf(eq(Value.of("a")), eq(Value.of("b")), eq(Value.of("c"))),
                        Value.of("c")),
                arguments("allOf() matches anything", allOf(), Value.of("anything")),
                arguments("textContainingIgnoreCase(admin) matches admin", textContainingIgnoreCase("admin"),
                        Value.of("admin")),
                arguments("textContainingIgnoreCase(admin) matches ADMIN", textContainingIgnoreCase("admin"),
                        Value.of("ADMIN")),
                arguments("textContainingIgnoreCase(admin) matches Super-Admin-User", textContainingIgnoreCase("admin"),
                        Value.of("Super-Admin-User")),
                arguments("textStartingWith(Hello) matches Hello World", textStartingWith("Hello"),
                        Value.of("Hello World")),
                arguments("textStartingWith(Hello) matches Hello", textStartingWith("Hello"), Value.of("Hello")),
                arguments("textStartingWithIgnoreCase(hello) matches Hello World", textStartingWithIgnoreCase("hello"),
                        Value.of("Hello World")),
                arguments("textStartingWithIgnoreCase(hello) matches HELLO", textStartingWithIgnoreCase("hello"),
                        Value.of("HELLO")),
                arguments("textStartingWithIgnoreCase(hello) matches hello", textStartingWithIgnoreCase("hello"),
                        Value.of("hello")),
                arguments("textEndingWith(.txt) matches file.txt", textEndingWith(".txt"), Value.of("file.txt")),
                arguments("textEndingWith(.txt) matches .txt", textEndingWith(".txt"), Value.of(".txt")),
                arguments("textEndingWithIgnoreCase(.txt) matches file.txt", textEndingWithIgnoreCase(".txt"),
                        Value.of("file.txt")),
                arguments("textEndingWithIgnoreCase(.txt) matches file.TXT", textEndingWithIgnoreCase(".txt"),
                        Value.of("file.TXT")),
                arguments("textEndingWithIgnoreCase(.txt) matches FILE.Txt", textEndingWithIgnoreCase(".txt"),
                        Value.of("FILE.Txt")),
                arguments("textEqualsIgnoreCase(Hello) matches Hello", textEqualsIgnoreCase("Hello"),
                        Value.of("Hello")),
                arguments("textEqualsIgnoreCase(Hello) matches hello", textEqualsIgnoreCase("Hello"),
                        Value.of("hello")),
                arguments("textEqualsIgnoreCase(Hello) matches HELLO", textEqualsIgnoreCase("Hello"),
                        Value.of("HELLO")),
                arguments("textIsEmpty() matches empty text", textIsEmpty(), Value.of("")),
                arguments("textIsBlank() matches empty text", textIsBlank(), Value.of("")),
                arguments("textIsBlank() matches a space", textIsBlank(), Value.of(" ")),
                arguments("textIsBlank() matches tabs and newlines", textIsBlank(), Value.of("  \t\n  ")),
                arguments("textHasLength(5) matches hello", textHasLength(5), Value.of("hello")),
                arguments("textHasLength(5) matches 12345", textHasLength(5), Value.of("12345")),
                arguments("textContainsInOrder(Hello, World, !) matches Hello World!",
                        textContainsInOrder("Hello", "World", "!"), Value.of("Hello World!")),
                arguments("textContainsInOrder(Hello, World, !) matches Hello beautiful World!",
                        textContainsInOrder("Hello", "World", "!"), Value.of("Hello beautiful World!")),
                arguments("textEqualsCompressingWhitespace(Hello World) matches Hello World",
                        textEqualsCompressingWhitespace("Hello World"), Value.of("Hello World")),
                arguments("textEqualsCompressingWhitespace(Hello World) matches padded text",
                        textEqualsCompressingWhitespace("Hello World"), Value.of("  Hello   World  ")),
                arguments("textEqualsCompressingWhitespace(Hello World) matches tab and newline",
                        textEqualsCompressingWhitespace("Hello World"), Value.of("Hello\t\nWorld")),
                arguments("numberEqualTo(42L) matches 42", numberEqualTo(42L), Value.of(42)),
                arguments("numberEqualTo(3.41) matches 3.41", numberEqualTo(3.41), Value.of(3.41)),
                arguments("numberEqualTo(BigDecimal 123.456) matches 123.456", numberEqualTo(new BigDecimal("123.456")),
                        Value.of(123.456)),
                arguments("greaterThan(3.1) matches 3.15", greaterThan(3.1), Value.of(3.15)),
                arguments("greaterThanOrEqualTo(10L) matches 10", greaterThanOrEqualTo(10L), Value.of(10)),
                arguments("greaterThanOrEqualTo(10L) matches 11", greaterThanOrEqualTo(10L), Value.of(11)),
                arguments("lessThan(3.41) matches 3.13", lessThan(3.41), Value.of(3.13)),
                arguments("lessThanOrEqualTo(10L) matches 10", lessThanOrEqualTo(10L), Value.of(10)),
                arguments("lessThanOrEqualTo(10L) matches 9", lessThanOrEqualTo(10L), Value.of(9)),
                arguments("between(5L, 10L) matches 5", between(5L, 10L), Value.of(5)),
                arguments("between(5L, 10L) matches 7", between(5L, 10L), Value.of(7)),
                arguments("between(5L, 10L) matches 10", between(5L, 10L), Value.of(10)),
                arguments("between(0.0, 1.0) matches 0.0", between(0.0, 1.0), Value.of(0.0)),
                arguments("between(0.0, 1.0) matches 0.5", between(0.0, 1.0), Value.of(0.5)),
                arguments("between(0.0, 1.0) matches 1.0", between(0.0, 1.0), Value.of(1.0)),
                arguments("numberEqualTo(2L) matches 2.0", numberEqualTo(2L), Value.of(2.0)),
                arguments("greaterThan(2L) matches 2.9", greaterThan(2L), Value.of(2.9)),
                arguments("lessThan(3L) matches 2.9", lessThan(3L), Value.of(2.9)),
                arguments("between(10L, 11L) matches 10.9", between(10L, 11L), Value.of(10.9)),
                arguments("closeTo(10.0, 0.1) matches 10.0", closeTo(10.0, 0.1), Value.of(10.0)),
                arguments("closeTo(10.0, 0.1) matches 10.05", closeTo(10.0, 0.1), Value.of(10.05)),
                arguments("closeTo(10.0, 0.1) matches 9.95", closeTo(10.0, 0.1), Value.of(9.95)),
                arguments("booleanEqualTo(true) matches true", booleanEqualTo(true), Value.TRUE),
                arguments("booleanEqualTo(false) matches false", booleanEqualTo(false), Value.FALSE),
                arguments("objectContainingKey(name) matches the person", objectContainingKey("name"), person),
                arguments("objectContainingKey(age) matches the person", objectContainingKey("age"), person),
                arguments("objectContainingKey(name, Alice) matches the person",
                        objectContainingKey("name", eq(Value.of("Alice"))), person),
                arguments("objectContainingKey(age, above 25) matches the person",
                        objectContainingKey("age", greaterThan(25L)), person),
                arguments("objectContainingKeys(a, b) matches the letters", objectContainingKeys("a", "b"), letters),
                arguments("objectContainingKeys(a, b, c) matches the letters", objectContainingKeys("a", "b", "c"),
                        letters),
                arguments("objectIsEmpty() matches an empty object", objectIsEmpty(), Value.ofObject(Map.of())),
                arguments("arrayContaining(2) matches [1, 2, 3]", arrayContaining(eq(Value.of(2))), numbers),
                arguments("arrayContaining(above 2) matches [1, 2, 3]", arrayContaining(greaterThan(2L)), numbers),
                arguments("arrayContainingAll(1, 3) matches [1, 2, 3]",
                        arrayContainingAll(eq(Value.of(1)), eq(Value.of(3))), numbers),
                arguments("arrayEveryItem(anyNumber()) matches [1, 2, 3]", arrayEveryItem(anyNumber()), numbers),
                arguments("arrayEveryItem(above 0) matches [1, 2, 3]", arrayEveryItem(greaterThan(0L)), numbers),
                arguments("arrayContainsExactly(1, 2, 3) matches [1, 2, 3]",
                        arrayContainsExactly(Value.of(1), Value.of(2), Value.of(3)), numbers),
                arguments("arrayContainsExactlyInAnyOrder(1, 2, 3) matches [1, 2, 3]",
                        arrayContainsExactlyInAnyOrder(Value.of(1), Value.of(2), Value.of(3)), numbers),
                arguments("arrayContainsExactlyInAnyOrder(3, 1, 2) matches [1, 2, 3]",
                        arrayContainsExactlyInAnyOrder(Value.of(3), Value.of(1), Value.of(2)), numbers),
                arguments("arrayIsEmpty() matches an empty array", arrayIsEmpty(), Value.ofArray()),
                arguments("arrayHasSize(3) matches [1, 2, 3]", arrayHasSize(3), numbers));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("when matcher rejects value then does not match")
    void whenMatcherRejectsValueThenDoesNotMatch(String description, MockingFunctionBroker.ArgumentMatcher matcher,
            Value value) {
        assertThat(matcher.matches(value)).isFalse();
    }

    static Stream<Arguments> whenMatcherRejectsValueThenDoesNotMatch() {
        val person  = person();
        val letters = letters();
        val numbers = oneTwoThree();
        return Stream.of(arguments("eq(test) does not match different", eq(Value.of("test")), Value.of("different")),
                arguments("eq(text 42) does not match number 42", eq(Value.of("42")), Value.of(42)),
                arguments("matching(target) does not match other", matching(v -> v.equals(Value.of("target"))),
                        Value.of("other")),
                arguments("anyText() does not match 42", anyText(), Value.of(42)),
                arguments("anyText() does not match true", anyText(), Value.TRUE),
                arguments("anyNumber() does not match text 42", anyNumber(), Value.of("42")),
                arguments("anyNumber() does not match true", anyNumber(), Value.TRUE),
                arguments("anyBoolean() does not match text true", anyBoolean(), Value.of("true")),
                arguments("anyBoolean() does not match 1", anyBoolean(), Value.of(1)),
                arguments("anyObject() does not match text that looks like JSON", anyObject(),
                        Value.of("{\"key\":\"value\"}")),
                arguments("anyObject() does not match text", anyObject(), Value.of("text")),
                arguments("anyObject() does not match 42", anyObject(), Value.of(42)),
                arguments("anyArray() does not match text that looks like JSON", anyArray(), Value.of("[1,2,3]")),
                arguments("anyArray() does not match text", anyArray(), Value.of("text")),
                arguments("anyArray() does not match 42", anyArray(), Value.of(42)),
                arguments("textContaining(admin) is case sensitive", textContaining("admin"), Value.of("ADMIN")),
                arguments("textContaining(admin) does not match user", textContaining("admin"), Value.of("user")),
                arguments("textContaining(admin) does not match 42", textContaining("admin"), Value.of(42)),
                arguments("textMatching(email) does not match not-an-email", textMatching(".+@.+\\..+"),
                        Value.of("not-an-email")),
                arguments("textMatching(email) does not match missing@domain", textMatching(".+@.+\\..+"),
                        Value.of("missing@domain")),
                arguments("textMatching(email) does not match @invalid.com", textMatching(".+@.+\\..+"),
                        Value.of("@invalid.com")),
                arguments("textMatching(.*) does not match 42", textMatching(".*"), Value.of(42)),
                arguments("textMatching(.*) does not match true", textMatching(".*"), Value.TRUE),
                arguments("greaterThan(10) does not match 10", greaterThan(10), Value.of(10)),
                arguments("greaterThan(10) does not match 9", greaterThan(10), Value.of(9)),
                arguments("greaterThan(10) does not match -5", greaterThan(10), Value.of(-5)),
                arguments("greaterThan(-5) does not match -5", greaterThan(-5), Value.of(-5)),
                arguments("greaterThan(-5) does not match -10", greaterThan(-5), Value.of(-10)),
                arguments("greaterThan(0) does not match text 100", greaterThan(0), Value.of("100")),
                arguments("greaterThan(0) does not match true", greaterThan(0), Value.TRUE),
                arguments("lessThan(10) does not match 10", lessThan(10), Value.of(10)),
                arguments("lessThan(10) does not match 11", lessThan(10), Value.of(11)),
                arguments("lessThan(100) does not match text 5", lessThan(100), Value.of("5")),
                arguments("lessThan(100) does not match false", lessThan(100), Value.FALSE),
                arguments("isNull() does not match text", isNull(), Value.of("text")),
                arguments("isNull() does not match 0", isNull(), Value.of(0)),
                arguments("isNull() does not match true", isNull(), Value.TRUE),
                arguments("not(anyText()) does not match text", not(anyText()), Value.of("text")),
                arguments("allOf(number, above 5, below 10) does not match 5",
                        allOf(anyNumber(), greaterThan(5), lessThan(10)), Value.of(5)),
                arguments("allOf(number, above 5, below 10) does not match 10",
                        allOf(anyNumber(), greaterThan(5), lessThan(10)), Value.of(10)),
                arguments("allOf(number, above 5, below 10) does not match text 7",
                        allOf(anyNumber(), greaterThan(5), lessThan(10)), Value.of("7")),
                arguments("anyOf(a, b, c) does not match d",
                        anyOf(eq(Value.of("a")), eq(Value.of("b")), eq(Value.of("c"))), Value.of("d")),
                arguments("anyOf() does not match anything", anyOf(), Value.of("anything")),
                arguments("textContainingIgnoreCase(admin) does not match user", textContainingIgnoreCase("admin"),
                        Value.of("user")),
                arguments("textStartingWith(Hello) is case sensitive", textStartingWith("Hello"),
                        Value.of("hello World")),
                arguments("textStartingWith(Hello) does not match Say Hello", textStartingWith("Hello"),
                        Value.of("Say Hello")),
                arguments("textStartingWithIgnoreCase(hello) does not match Say Hello",
                        textStartingWithIgnoreCase("hello"), Value.of("Say Hello")),
                arguments("textEndingWith(.txt) is case sensitive", textEndingWith(".txt"), Value.of("file.TXT")),
                arguments("textEndingWith(.txt) does not match file.txt.bak", textEndingWith(".txt"),
                        Value.of("file.txt.bak")),
                arguments("textEqualsIgnoreCase(Hello) does not match trailing space", textEqualsIgnoreCase("Hello"),
                        Value.of("Hello ")),
                arguments("textIsEmpty() does not match a space", textIsEmpty(), Value.of(" ")),
                arguments("textIsEmpty() does not match text", textIsEmpty(), Value.of("text")),
                arguments("textIsBlank() does not match text", textIsBlank(), Value.of("text")),
                arguments("textHasLength(5) does not match hi", textHasLength(5), Value.of("hi")),
                arguments("textHasLength(5) does not match toolong", textHasLength(5), Value.of("toolong")),
                arguments("textContainsInOrder(Hello, World, !) does not match World Hello!",
                        textContainsInOrder("Hello", "World", "!"), Value.of("World Hello!")),
                arguments("textContainsInOrder(Hello, World, !) does not match Hello World",
                        textContainsInOrder("Hello", "World", "!"), Value.of("Hello World")),
                arguments("textEqualsCompressingWhitespace(Hello World) does not match HelloWorld",
                        textEqualsCompressingWhitespace("Hello World"), Value.of("HelloWorld")),
                arguments("numberEqualTo(42L) does not match 43", numberEqualTo(42L), Value.of(43)),
                arguments("numberEqualTo(3.41) does not match 3.15", numberEqualTo(3.41), Value.of(3.15)),
                arguments("greaterThan(3.41) does not match 3.41", greaterThan(3.41), Value.of(3.41)),
                arguments("greaterThan(3.41) does not match 3.13", greaterThan(3.41), Value.of(3.13)),
                arguments("greaterThanOrEqualTo(10L) does not match 9", greaterThanOrEqualTo(10L), Value.of(9)),
                arguments("lessThan(3.41) does not match 3.41", lessThan(3.41), Value.of(3.41)),
                arguments("lessThan(3.41) does not match 3.42", lessThan(3.41), Value.of(3.42)),
                arguments("lessThanOrEqualTo(10L) does not match 11", lessThanOrEqualTo(10L), Value.of(11)),
                arguments("between(5L, 10L) does not match 4", between(5L, 10L), Value.of(4)),
                arguments("between(5L, 10L) does not match 11", between(5L, 10L), Value.of(11)),
                arguments("between(0.0, 1.0) does not match -0.1", between(0.0, 1.0), Value.of(-0.1)),
                arguments("between(0.0, 1.0) does not match 1.1", between(0.0, 1.0), Value.of(1.1)),
                arguments("numberEqualTo(2L) does not truncate 2.9", numberEqualTo(2L), Value.of(2.9)),
                arguments("greaterThan(3L) does not match 2.9", greaterThan(3L), Value.of(2.9)),
                arguments("lessThan(2L) does not match 2.9", lessThan(2L), Value.of(2.9)),
                arguments("greaterThanOrEqualTo(3L) does not match 2.9", greaterThanOrEqualTo(3L), Value.of(2.9)),
                arguments("lessThanOrEqualTo(2L) does not match 2.9", lessThanOrEqualTo(2L), Value.of(2.9)),
                arguments("between(10L, 10L) does not match 10.9", between(10L, 10L), Value.of(10.9)),
                arguments("closeTo(10.0, 0.1) does not match 10.2", closeTo(10.0, 0.1), Value.of(10.2)),
                arguments("closeTo(10.0, 0.1) does not match 9.8", closeTo(10.0, 0.1), Value.of(9.8)),
                arguments("booleanEqualTo(true) does not match false", booleanEqualTo(true), Value.FALSE),
                arguments("booleanEqualTo(false) does not match true", booleanEqualTo(false), Value.TRUE),
                arguments("booleanEqualTo(true) does not match text true", booleanEqualTo(true), Value.of("true")),
                arguments("booleanEqualTo(true) does not match 1", booleanEqualTo(true), Value.of(1)),
                arguments("objectContainingKey(email) does not match the person", objectContainingKey("email"), person),
                arguments("objectContainingKey(key) does not match text", objectContainingKey("key"), Value.of("text")),
                arguments("objectContainingKey(key) does not match 42", objectContainingKey("key"), Value.of(42)),
                arguments("objectContainingKey(name, Bob) does not match the person",
                        objectContainingKey("name", eq(Value.of("Bob"))), person),
                arguments("objectContainingKey(age, above 35) does not match the person",
                        objectContainingKey("age", greaterThan(35L)), person),
                arguments("objectContainingKeys(a, d) does not match the letters", objectContainingKeys("a", "d"),
                        letters),
                arguments("objectIsEmpty() does not match a non-empty object", objectIsEmpty(),
                        Value.ofObject(Map.of("key", Value.of("value")))),
                arguments("arrayContaining(5) does not match [1, 2, 3]", arrayContaining(eq(Value.of(5))), numbers),
                arguments("arrayContaining(any()) does not match text", arrayContaining(any()), Value.of("text")),
                arguments("arrayContaining(any()) does not match 42", arrayContaining(any()), Value.of(42)),
                arguments("arrayContainingAll(1, 1) needs two distinct elements",
                        arrayContainingAll(eq(Value.of(1)), eq(Value.of(1))), numbers),
                arguments("arrayContainingAll(1, 5) does not match [1, 2, 3]",
                        arrayContainingAll(eq(Value.of(1)), eq(Value.of(5))), numbers),
                arguments("arrayEveryItem(anyNumber()) does not match [1, two]", arrayEveryItem(anyNumber()),
                        Value.ofArray(Value.of(1), Value.of("two"))),
                arguments("arrayContainsExactly(3, 2, 1) does not match [1, 2, 3]",
                        arrayContainsExactly(Value.of(3), Value.of(2), Value.of(1)), numbers),
                arguments("arrayContainsExactly(1, 2) does not match [1, 2, 3]",
                        arrayContainsExactly(Value.of(1), Value.of(2)), numbers),
                arguments("arrayContainsExactlyInAnyOrder(1, 2) does not match [1, 2, 3]",
                        arrayContainsExactlyInAnyOrder(Value.of(1), Value.of(2)), numbers),
                arguments("arrayContainsExactlyInAnyOrder(1, 2, 4) does not match [1, 2, 3]",
                        arrayContainsExactlyInAnyOrder(Value.of(1), Value.of(2), Value.of(4)), numbers),
                arguments("arrayIsEmpty() does not match [1]", arrayIsEmpty(), Value.ofArray(Value.of(1))),
                arguments("arrayHasSize(2) does not match [1, 2, 3]", arrayHasSize(2), numbers),
                arguments("arrayHasSize(4) does not match [1, 2, 3]", arrayHasSize(4), numbers));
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

    private static Value person() {
        return Value.ofObject(Map.of("name", Value.of("Alice"), "age", Value.of(30)));
    }

    private static Value letters() {
        return Value.ofObject(Map.of("a", Value.of(1), "b", Value.of(2), "c", Value.of(3)));
    }

    private static Value oneTwoThree() {
        return Value.ofArray(Value.of(1), Value.of(2), Value.of(3));
    }
}
