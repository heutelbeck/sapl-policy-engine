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

import static io.sapl.documentation.LibraryDocumentationExtractor.extractFunctionLibrary;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.documentation.EntryDocumentation;
import io.sapl.api.model.*;
import io.sapl.functions.DefaultFunctionBroker;

import lombok.val;

@DisplayName("SemVerFunctionLibrary")
class SemVerFunctionLibraryTests {

    @Test
    @DisplayName("publishes the semantic version function catalog")
    void whenDocumentedThenPublishesCanonicalFunctionCatalog() {
        val documentation = extractFunctionLibrary(SemVerFunctionLibrary.class);

        assertThat(documentation.entries()).extracting(EntryDocumentation::name).containsExactlyInAnyOrder("parse",
                "isValid", "compare", "equals", "isLower", "isHigher", "isLowerOrEqual", "isHigherOrEqual",
                "haveSameMajor", "haveSameMinor", "haveSamePatch", "isCompatibleWith", "isBetween", "isPreRelease",
                "isStable", "getMajor", "getMinor", "getPatch", "satisfies", "maxSatisfying", "minSatisfying", "coerce",
                "diff");
    }

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new SemVerFunctionLibrary())).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "1.0.0", "2.3.5", "0.0.1", "10.20.30", "1.0.0-alpha", "1.0.0-beta.1",
            "1.0.0-rc.2+build.456", "v1.0.0", "1.2.3-alpha.beta+build.123" })
    void isValidWhenValidVersionThenReturnsTrue(String version) {
        val result = SemVerFunctionLibrary.isValid(Value.of(version));

        assertThat(result).isEqualTo(Value.TRUE);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = { "1.0", "1", "a.b.c", "1.0.0.0", "", "1.0.0-", "1.0.0+", "v", "vv1.0.0", "1.2.3.4",
            "V1.0.0" })
    void isValidWhenInvalidVersionThenReturnsFalse(String version) {
        val result = SemVerFunctionLibrary.isValid(Value.of(version));

        assertThat(result).isEqualTo(Value.FALSE);
    }

    @Test
    void isValidWhenUppercaseVPrefixThenNotSupported() {
        assertThat(SemVerFunctionLibrary.isValid(Value.of("V1.0.0"))).isEqualTo(Value.FALSE);
        assertThat(SemVerFunctionLibrary.parse(Value.of("V1.0.0"))).isInstanceOf(ErrorValue.class);
    }

    @Test
    void parseWhenSimpleVersionThenReturnsCorrectComponents() {
        val result = SemVerFunctionLibrary.parse(Value.of("2.3.5"));

        assertThat(result).isInstanceOf(ObjectValue.class);
        val parsed = (ObjectValue) result;
        assertThat(parsed).satisfies(actual -> assertThat(actual.get("version")).isEqualTo(Value.of("2.3.5")),
                actual -> assertThat(actual.get("major")).isEqualTo(Value.of(2)),
                actual -> assertThat(actual.get("minor")).isEqualTo(Value.of(3)),
                actual -> assertThat(actual.get("patch")).isEqualTo(Value.of(5)),
                actual -> assertThat(actual.get("isStable")).isEqualTo(Value.TRUE),
                actual -> assertThat(actual.get("isPreRelease")).isEqualTo(Value.FALSE),
                actual -> assertThat((ArrayValue) actual.get("preRelease")).isEmpty(),
                actual -> assertThat((ArrayValue) actual.get("buildMetadata")).isEmpty());
    }

    @Test
    void parseWhenPreReleaseVersionThenReturnsPreReleaseArray() {
        val result = SemVerFunctionLibrary.parse(Value.of("1.0.0-alpha.beta.1"));

        assertThat(result).isInstanceOf(ObjectValue.class);
        val parsed = (ObjectValue) result;
        assertThat(parsed).satisfies(actual -> assertThat(actual.get("isStable")).isEqualTo(Value.FALSE),
                actual -> assertThat(actual.get("isPreRelease")).isEqualTo(Value.TRUE));

        val preReleaseArray = (ArrayValue) parsed.get("preRelease");
        assertThat(preReleaseArray).hasSize(3).satisfies(
                actual -> assertThat(actual.get(0)).isEqualTo(Value.of("alpha")),
                actual -> assertThat(actual.get(1)).isEqualTo(Value.of("beta")),
                actual -> assertThat(actual.get(2)).isEqualTo(Value.of("1")));
    }

    @Test
    void parseWhenBuildMetadataThenReturnsBuildMetadataArray() {
        val result = SemVerFunctionLibrary.parse(Value.of("1.0.0+build.123.sha.5114f85"));

        assertThat(result).isInstanceOf(ObjectValue.class);
        val parsed = (ObjectValue) result;

        val buildMetadataArray = (ArrayValue) parsed.get("buildMetadata");
        assertThat(buildMetadataArray).hasSize(4).satisfies(
                actual -> assertThat(actual.get(0)).isEqualTo(Value.of("build")),
                actual -> assertThat(actual.get(1)).isEqualTo(Value.of("123")),
                actual -> assertThat(actual.get(2)).isEqualTo(Value.of("sha")),
                actual -> assertThat(actual.get(3)).isEqualTo(Value.of("5114f85")));
    }

    @Test
    void parseWhenFullVersionThenReturnsAllComponents() {
        val result = SemVerFunctionLibrary.parse(Value.of("1.2.3-rc.1+build.456"));

        assertThat(result).isInstanceOf(ObjectValue.class);
        val parsed = (ObjectValue) result;
        assertThat(parsed).satisfies(
                actual -> assertThat(actual.get("version")).isEqualTo(Value.of("1.2.3-rc.1+build.456")),
                actual -> assertThat(actual.get("major")).isEqualTo(Value.of(1)),
                actual -> assertThat(actual.get("minor")).isEqualTo(Value.of(2)),
                actual -> assertThat(actual.get("patch")).isEqualTo(Value.of(3)),
                actual -> assertThat(actual.get("isStable")).isEqualTo(Value.FALSE),
                actual -> assertThat(actual.get("isPreRelease")).isEqualTo(Value.TRUE));

        val preRelease = (ArrayValue) parsed.get("preRelease");
        assertThat(preRelease).hasSize(2).satisfies(actual -> assertThat(actual.get(0)).isEqualTo(Value.of("rc")),
                actual -> assertThat(actual.get(1)).isEqualTo(Value.of("1")));

        val buildMetadata = (ArrayValue) parsed.get("buildMetadata");
        assertThat(buildMetadata).hasSize(2).satisfies(actual -> assertThat(actual.get(0)).isEqualTo(Value.of("build")),
                actual -> assertThat(actual.get(1)).isEqualTo(Value.of("456")));
    }

    @Test
    void parseWhenVPrefixThenStripsPrefix() {
        val result = SemVerFunctionLibrary.parse(Value.of("v2.5.8"));

        assertThat(result).isInstanceOf(ObjectValue.class);
        val parsed = (ObjectValue) result;
        assertThat(parsed).satisfies(actual -> assertThat(actual.get("version")).isEqualTo(Value.of("2.5.8")),
                actual -> assertThat(actual.get("major")).isEqualTo(Value.of(2)));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = { "1.0", "invalid", "1.0.0.0", "", "abc" })
    void parseWhenInvalidVersionThenReturnsError(String invalidVersion) {
        val result = SemVerFunctionLibrary.parse(Value.of(invalidVersion));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.0.0, 1.0.0, 0", "1.0.0, 2.0.0, -1", "2.0.0, 1.0.0, 1", "1.0.0, 1.1.0, -1", "1.1.0, 1.0.0, 1",
            "1.0.0, 1.0.1, -1", "1.0.1, 1.0.0, 1", "1.0.0, 1.0.0-alpha, 1", "1.0.0-alpha, 1.0.0, -1",
            "1.0.0-alpha, 1.0.0-beta, -1", "1.0.0-beta, 1.0.0-alpha, 1", "1.0.0+build.1, 1.0.0+build.2, 0",
            "v1.0.0, 1.0.0, 0" })
    void compareWhenValidVersionsThenReturnsCorrectResult(String version1, String version2, int expected) {
        val result = SemVerFunctionLibrary.compare(Value.of(version1), Value.of(version2));

        assertThat(result).isNotInstanceOf(ErrorValue.class)
                .satisfies(actual -> assertThat(((NumberValue) actual).value().intValue()).isEqualTo(expected));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = { "1.0", "invalid", "", "a.b.c" })
    void compareWhenInvalidVersionThenReturnsError(String invalidVersion) {
        val result = SemVerFunctionLibrary.compare(Value.of(invalidVersion), Value.of("1.0.0"));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.0.0, 1.0.0, true", "1.0.0, 2.0.0, false", "1.0.0+build.1, 1.0.0+build.2, true",
            "1.0.0-alpha, 1.0.0-alpha, true", "1.0.0-alpha, 1.0.0-beta, false", "v1.0.0, 1.0.0, true" })
    void equalsWhenValidVersionsThenReturnsCorrectResult(String version1, String version2, boolean expected) {
        val result = SemVerFunctionLibrary.equals(Value.of(version1), Value.of(version2));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.0.0, 2.0.0, true", "2.0.0, 1.0.0, false", "1.0.0, 1.0.0, false", "1.0.0-alpha, 1.0.0, true",
            "1.0.0-alpha, 1.0.0-beta, true" })
    void isLowerWhenValidVersionsThenReturnsCorrectResult(String version1, String version2, boolean expected) {
        val result = SemVerFunctionLibrary.isLower(Value.of(version1), Value.of(version2));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "2.0.0, 1.0.0, true", "1.0.0, 2.0.0, false", "1.0.0, 1.0.0, false", "1.0.0, 1.0.0-alpha, true",
            "1.0.0-beta, 1.0.0-alpha, true" })
    void isHigherWhenValidVersionsThenReturnsCorrectResult(String version1, String version2, boolean expected) {
        val result = SemVerFunctionLibrary.isHigher(Value.of(version1), Value.of(version2));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.0.0, 2.0.0, true", "2.0.0, 1.0.0, false", "1.0.0, 1.0.0, true", "2.0.0, 2.0.0, true",
            "1.0.0-alpha, 1.0.0, true" })
    void isLowerOrEqualWhenValidVersionsThenReturnsCorrectResult(String version1, String version2, boolean expected) {
        val result = SemVerFunctionLibrary.isLowerOrEqual(Value.of(version1), Value.of(version2));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "2.0.0, 1.0.0, true", "1.0.0, 2.0.0, false", "1.0.0, 1.0.0, true", "2.0.0, 2.0.0, true",
            "1.0.0, 1.0.0-alpha, true" })
    void isHigherOrEqualWhenValidVersionsThenReturnsCorrectResult(String version1, String version2, boolean expected) {
        val result = SemVerFunctionLibrary.isHigherOrEqual(Value.of(version1), Value.of(version2));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.0.0, 1.5.3, true", "1.0.0, 2.0.0, false", "2.3.5, 2.8.1, true", "1.0.0-alpha, 1.0.0-beta, true" })
    void haveSameMajorWhenValidVersionsThenReturnsCorrectResult(String version1, String version2, boolean expected) {
        val result = SemVerFunctionLibrary.haveSameMajor(Value.of(version1), Value.of(version2));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.2.0, 1.2.5, true", "1.2.0, 1.3.0, false", "1.2.0, 2.2.0, false", "2.3.1, 2.3.9, true" })
    void haveSameMinorWhenValidVersionsThenReturnsCorrectResult(String version1, String version2, boolean expected) {
        val result = SemVerFunctionLibrary.haveSameMinor(Value.of(version1), Value.of(version2));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.2.3, 1.2.3, true", "1.2.3, 1.2.4, false", "1.2.3, 1.3.3, false", "1.2.3-alpha, 1.2.3-beta, true" })
    void haveSamePatchWhenValidVersionsThenReturnsCorrectResult(String version1, String version2, boolean expected) {
        val result = SemVerFunctionLibrary.haveSamePatch(Value.of(version1), Value.of(version2));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "2.5.0, 2.0.0, true", "2.0.0, 3.0.0, false", "0.2.0, 0.2.5, true", "0.2.0, 0.3.0, false",
            "1.5.0, 1.0.0, true" })
    void isCompatibleWithWhenValidVersionsThenReturnsCorrectResult(String version1, String version2, boolean expected) {
        val result = SemVerFunctionLibrary.isCompatibleWith(Value.of(version1), Value.of(version2));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @Test
    void isCompatibleWithWhenMajorZeroThenRequiresSameMinor() {
        assertThat(SemVerFunctionLibrary.isCompatibleWith(Value.of("0.2.5"), Value.of("0.2.0"))).isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.isCompatibleWith(Value.of("0.3.0"), Value.of("0.2.0"))).isEqualTo(Value.FALSE);
    }

    @Test
    void isCompatibleWithWhenMajorNonZeroThenRequiresSameMajor() {
        assertThat(SemVerFunctionLibrary.isCompatibleWith(Value.of("1.5.0"), Value.of("1.0.0"))).isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.isCompatibleWith(Value.of("2.0.0"), Value.of("1.9.9"))).isEqualTo(Value.FALSE);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "2.0.0, 1.0.0, 3.0.0, true", "1.0.0, 1.0.0, 3.0.0, true", "3.0.0, 1.0.0, 3.0.0, true",
            "0.5.0, 1.0.0, 3.0.0, false", "4.0.0, 1.0.0, 3.0.0, false" })
    void isBetweenWhenValidVersionsThenReturnsCorrectResult(String version, String minimum, String maximum,
            boolean expected) {
        val result = SemVerFunctionLibrary.isBetween(Value.of(version), Value.of(minimum), Value.of(maximum));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "1.0", "invalid" })
    void isBetweenWhenInvalidVersionThenReturnsError(String invalidVersion) {
        val result = SemVerFunctionLibrary.isBetween(Value.of(invalidVersion), Value.of("1.0.0"), Value.of("2.0.0"));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.0.0-alpha, true", "1.0.0-beta.1, true", "1.0.0, false", "1.0.0+build.123, false", "0.1.0, false",
            "0.0.0, false", "0.1.0-alpha, true" })
    void isPreReleaseWhenValidVersionThenReturnsCorrectResult(String version, boolean expected) {
        val result = SemVerFunctionLibrary.isPreRelease(Value.of(version));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.0.0, true", "1.0.0+build.123, true", "1.0.0-alpha, false", "1.0.0-beta.1, false" })
    void isStableWhenValidVersionThenReturnsCorrectResult(String version, boolean expected) {
        val result = SemVerFunctionLibrary.isStable(Value.of(version));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "1.0", "invalid" })
    void isPreReleaseWhenInvalidVersionThenReturnsError(String invalidVersion) {
        val result = SemVerFunctionLibrary.isPreRelease(Value.of(invalidVersion));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.0.0, 1", "2.3.5, 2", "10.20.30, 10", "0.1.0, 0" })
    void getMajorWhenValidVersionThenReturnsCorrectValue(String version, int expected) {
        val result = SemVerFunctionLibrary.getMajor(Value.of(version));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.0.0, 0", "2.3.5, 3", "10.20.30, 20", "0.1.0, 1" })
    void getMinorWhenValidVersionThenReturnsCorrectValue(String version, int expected) {
        val result = SemVerFunctionLibrary.getMinor(Value.of(version));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.0.0, 0", "2.3.5, 5", "10.20.30, 30", "0.1.2, 2" })
    void getPatchWhenValidVersionThenReturnsCorrectValue(String version, int expected) {
        val result = SemVerFunctionLibrary.getPatch(Value.of(version));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "1.0", "invalid" })
    void getMajorWhenInvalidVersionThenReturnsError(String invalidVersion) {
        val result = SemVerFunctionLibrary.getMajor(Value.of(invalidVersion));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("satisfiesTestCases")
    void satisfiesWhenValidInputsThenReturnsCorrectResult(String version, String range, boolean expected) {
        val result = SemVerFunctionLibrary.satisfies(Value.of(version), Value.of(range));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    private static Stream<Arguments> satisfiesTestCases() {
        return Stream.of(arguments("5.0.0", "^0.x", false), arguments("0.0.9", "^0.0.x", true),
                arguments("2.5.0", ">=2.0.0", true), arguments("1.5.0", ">=2.0.0", false),
                arguments("2.5.0", ">=2.0.0 <3.0.0", true), arguments("3.0.0", ">=2.0.0 <3.0.0", false),
                arguments("1.2.5", "1.2.x", true), arguments("1.3.0", "1.2.x", false),
                arguments("1.2.5", "~1.2.3", true), arguments("1.3.0", "~1.2.3", false),
                arguments("1.5.0", "^1.2.3", true), arguments("2.0.0", "^1.2.3", false));
    }

    @Test
    void satisfiesWhenHyphenRangeThenWorksCorrectly() {
        assertThat(SemVerFunctionLibrary.satisfies(Value.of("1.2.3"), Value.of("1.2.3 - 2.3.4"))).isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.satisfies(Value.of("2.0.0"), Value.of("1.2.3 - 2.3.4"))).isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.satisfies(Value.of("3.0.0"), Value.of("1.2.3 - 2.3.4")))
                .isEqualTo(Value.FALSE);
    }

    @Test
    void satisfiesWhenLogicalOrThenWorksCorrectly() {
        assertThat(SemVerFunctionLibrary.satisfies(Value.of("1.0.0"), Value.of(">=1.0.0 || >=2.0.0")))
                .isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.satisfies(Value.of("2.5.0"), Value.of(">=1.0.0 || >=2.0.0")))
                .isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.satisfies(Value.of("0.5.0"), Value.of(">=1.0.0 || >=2.0.0")))
                .isEqualTo(Value.FALSE);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "1.0", "invalid" })
    void satisfiesWhenInvalidVersionThenReturnsError(String invalidVersion) {
        val result = SemVerFunctionLibrary.satisfies(Value.of(invalidVersion), Value.of(">=1.0.0"));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void satisfiesWhenInvalidRangeThenReturnsError() {
        val result = SemVerFunctionLibrary.satisfies(Value.of("1.0.0"), Value.of(">>invalid<<"));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void maxSatisfyingWhenMatchingVersionsThenReturnsHighest() {
        val versions = createVersionArray("1.5.0", "2.1.0", "2.5.0", "3.0.0");
        val result   = SemVerFunctionLibrary.maxSatisfying(versions, Value.of(">=2.0.0 <3.0.0"));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of("2.5.0"));
    }

    @Test
    void maxSatisfyingWhenNoMatchesThenReturnsNull() {
        val versions = createVersionArray("1.5.0", "1.6.0", "1.7.0");
        val result   = SemVerFunctionLibrary.maxSatisfying(versions, Value.of(">=2.0.0"));

        assertThat(result).isEqualTo(Value.NULL);
    }

    @Test
    void maxSatisfyingWhenEmptyArrayThenReturnsNull() {
        val result = SemVerFunctionLibrary.maxSatisfying(Value.EMPTY_ARRAY, Value.of(">=1.0.0"));

        assertThat(result).isEqualTo(Value.NULL);
    }

    @Test
    void maxSatisfyingWhenMixedTypesThenReturnsIndexedError() {
        val array = ArrayValue.builder().add(Value.of("1.0.0")).add(Value.of(123)).add(Value.of("2.0.0"))
                .add(Value.TRUE).add(Value.of("1.5.0")).build();

        val result = SemVerFunctionLibrary.maxSatisfying(array, Value.of(">=1.0.0"));

        assertThat(result).isEqualTo(Value.error(SemVerFunctionLibrary.ERROR_INVALID_VERSION_AT_INDEX, 1));
    }

    @Test
    void maxSatisfyingWhenInvalidRangeThenReturnsError() {
        val versions = createVersionArray("1.0.0", "2.0.0");
        val result   = SemVerFunctionLibrary.maxSatisfying(versions, Value.of(">>invalid<<"));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void minSatisfyingWhenMatchingVersionsThenReturnsLowest() {
        val versions = createVersionArray("1.5.0", "2.1.0", "2.5.0", "3.0.0");
        val result   = SemVerFunctionLibrary.minSatisfying(versions, Value.of(">=2.0.0 <3.0.0"));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of("2.1.0"));
    }

    @Test
    void minSatisfyingWhenNoMatchesThenReturnsNull() {
        val versions = createVersionArray("1.5.0", "1.6.0", "1.7.0");
        val result   = SemVerFunctionLibrary.minSatisfying(versions, Value.of(">=2.0.0"));

        assertThat(result).isEqualTo(Value.NULL);
    }

    @Test
    void minSatisfyingWhenEmptyArrayThenReturnsNull() {
        val result = SemVerFunctionLibrary.minSatisfying(Value.EMPTY_ARRAY, Value.of(">=1.0.0"));

        assertThat(result).isEqualTo(Value.NULL);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.2.3, 1.2.3", "1.2, 1.2.0", "1, 1.0.0", "v1.2.3, 1.2.3", "v1.2, 1.2.0" })
    void coerceWhenPartialVersionsThenNormalizes(String input, String expected) {
        val result = SemVerFunctionLibrary.coerce(Value.of(input));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @Test
    void coerceWhenWhitespaceThenNormalizes() {
        val result = SemVerFunctionLibrary.coerce(Value.of("   1.2.3   "));

        assertThat(result).isNotInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = { "", "abc", "not-a-version" })
    void coerceWhenInvalidInputThenReturnsError(String invalidInput) {
        val result = SemVerFunctionLibrary.coerce(Value.of(invalidInput));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "1.0.0, 1.0.0, none", "1.0.0, 2.0.0, major", "1.0.0, 1.1.0, minor", "1.0.0, 1.0.1, patch",
            "1.0.0, 1.0.0-alpha, prerelease", "1.0.0-alpha, 1.0.0, prerelease", "1.0.0-alpha, 1.0.0-beta, prerelease",
            "2.3.5, 2.3.5+build, none" })
    void diffWhenValidVersionsThenReturnsChangeType(String version1, String version2, String expected) {
        val result = SemVerFunctionLibrary.diff(Value.of(version1), Value.of(version2));

        assertThat(result).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "1.0", "invalid" })
    void diffWhenInvalidVersionThenReturnsError(String invalidVersion) {
        val result = SemVerFunctionLibrary.diff(Value.of(invalidVersion), Value.of("1.0.0"));

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void buildMetadataPresentThenIgnoredInComparison() {
        val version1 = Value.of("1.0.0+build.1");
        val version2 = Value.of("1.0.0+build.2");
        val version3 = Value.of("1.0.0");

        assertThat(SemVerFunctionLibrary.equals(version1, version2)).isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.equals(version1, version3)).isEqualTo(Value.TRUE);

        val compareResult = SemVerFunctionLibrary.compare(version1, version2);
        assertThat(compareResult).isNotInstanceOf(ErrorValue.class)
                .satisfies(actual -> assertThat(((NumberValue) actual).value().intValue()).isZero());
    }

    @Test
    void preReleaseVersionsThenComparedCorrectly() {
        assertThat(SemVerFunctionLibrary.isLower(Value.of("1.0.0-alpha"), Value.of("1.0.0-beta")))
                .isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.isLower(Value.of("1.0.0-beta"), Value.of("1.0.0-rc.1"))).isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.isLower(Value.of("1.0.0-rc.1"), Value.of("1.0.0"))).isEqualTo(Value.TRUE);
    }

    @Test
    void vPrefixPresentThenHandledConsistently() {
        assertThat(SemVerFunctionLibrary.equals(Value.of("v1.2.3"), Value.of("1.2.3"))).isEqualTo(Value.TRUE);

        val compareResult = SemVerFunctionLibrary.compare(Value.of("v1.2.3"), Value.of("1.2.3"));
        assertThat(compareResult).isNotInstanceOf(ErrorValue.class)
                .satisfies(actual -> assertThat(((NumberValue) actual).value().intValue()).isZero());
    }

    @Test
    void rangeWorkflowThenWorksEndToEnd() {
        val versions = createVersionArray("1.5.0", "2.1.0", "2.5.0", "3.0.0");
        val range    = Value.of(">=2.0.0 <3.0.0");

        val maxVersion = SemVerFunctionLibrary.maxSatisfying(versions, range);
        val minVersion = SemVerFunctionLibrary.minSatisfying(versions, range);

        assertThat(maxVersion).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of("2.5.0"));
        assertThat(minVersion).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of("2.1.0"));

        assertThat(SemVerFunctionLibrary.satisfies(Value.of("2.3.0"), range)).isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.satisfies(Value.of("3.0.0"), range)).isEqualTo(Value.FALSE);
    }

    @Test
    void coerceAndValidateWorkflowThenWorksCorrectly() {
        val input   = Value.of("v1.2");
        val coerced = SemVerFunctionLibrary.coerce(input);

        assertThat(coerced).isNotInstanceOf(ErrorValue.class).isEqualTo(Value.of("1.2.0"));

        val isValid = SemVerFunctionLibrary.isValid((TextValue) coerced);
        assertThat(isValid).isEqualTo(Value.TRUE);

        val satisfies = SemVerFunctionLibrary.satisfies((TextValue) coerced, Value.of(">=1.0.0"));
        assertThat(satisfies).isEqualTo(Value.TRUE);
    }

    @Test
    void diffForDeploymentDecisionThenProvidesCorrectChangeType() {
        val current = Value.of("1.5.0");

        assertThat(SemVerFunctionLibrary.diff(current, Value.of("1.5.1"))).isEqualTo(Value.of("patch"));
        assertThat(SemVerFunctionLibrary.diff(current, Value.of("1.6.0"))).isEqualTo(Value.of("minor"));
        assertThat(SemVerFunctionLibrary.diff(current, Value.of("2.0.0"))).isEqualTo(Value.of("major"));
    }

    @Test
    void rangeExpressionWhenNoMatchesThenReturnsNull() {
        val versions = createVersionArray("1.0.0", "1.5.0", "1.9.9");
        val result   = SemVerFunctionLibrary.maxSatisfying(versions, Value.of(">=2.0.0"));

        assertThat(result).isEqualTo(Value.NULL);
    }

    @Test
    void satisfiesWhenComplexRangeThenEvaluatesCorrectly() {
        assertThat(SemVerFunctionLibrary.satisfies(Value.of("2.5.0"), Value.of(">=2.0.0 <3.0.0")))
                .isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.satisfies(Value.of("3.0.0"), Value.of(">=2.0.0 <3.0.0")))
                .isEqualTo(Value.FALSE);
        assertThat(SemVerFunctionLibrary.satisfies(Value.of("1.9.9"), Value.of(">=2.0.0 <3.0.0")))
                .isEqualTo(Value.FALSE);
    }

    @Test
    void arrayContainsNonStringsThenReturnsIndexedError() {
        val array = ArrayValue.builder().add(Value.of("1.0.0")).add(Value.of(42)).add(Value.of("2.0.0"))
                .add(ObjectValue.builder().build()).add(Value.of("1.5.0")).add(Value.EMPTY_ARRAY).build();

        val result = SemVerFunctionLibrary.maxSatisfying(array, Value.of("*"));

        assertThat(result).isEqualTo(Value.error(SemVerFunctionLibrary.ERROR_INVALID_VERSION_AT_INDEX, 1));
    }

    @Test
    void versionWithOnlyBuildMetadataThenHandledCorrectly() {
        val version1 = Value.of("1.0.0+build123");
        val version2 = Value.of("1.0.0+build456");

        assertThat(SemVerFunctionLibrary.equals(version1, version2)).isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.diff(version1, version2)).isNotInstanceOf(ErrorValue.class)
                .isEqualTo(Value.of("none"));
    }

    @Test
    void zeroMajorVersionCompatibilityThenStrictMinorMatch() {
        assertThat(SemVerFunctionLibrary.isCompatibleWith(Value.of("0.1.0"), Value.of("0.1.5"))).isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.isCompatibleWith(Value.of("0.1.9"), Value.of("0.1.0"))).isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.isCompatibleWith(Value.of("0.2.0"), Value.of("0.1.0"))).isEqualTo(Value.FALSE);
        assertThat(SemVerFunctionLibrary.isCompatibleWith(Value.of("0.1.0"), Value.of("0.2.0"))).isEqualTo(Value.FALSE);
    }

    @Test
    void multiplePrereleaseIdentifiersThenComparedCorrectly() {
        assertThat(SemVerFunctionLibrary.isLower(Value.of("1.0.0-alpha"), Value.of("1.0.0-alpha.1")))
                .isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.isLower(Value.of("1.0.0-alpha.1"), Value.of("1.0.0-alpha.2")))
                .isEqualTo(Value.TRUE);
        assertThat(SemVerFunctionLibrary.isLower(Value.of("1.0.0-1"), Value.of("1.0.0-2"))).isEqualTo(Value.TRUE);
    }

    private static ArrayValue createVersionArray(String... versions) {
        return Value.ofArray(Stream.of(versions).map(Value::of).toArray(Value[]::new));
    }

    @Test
    @DisplayName("parse reports a major zero release without identifiers as no pre-release")
    void parseWhenMajorIsZeroWithoutIdentifiersThenIsNotPreRelease() {
        assertThat(SemVerFunctionLibrary.parse(Value.of("0.1.0"))).isInstanceOfSatisfying(ObjectValue.class,
                parsed -> assertThat(parsed).containsEntry("isPreRelease", Value.FALSE).containsEntry("isStable",
                        Value.FALSE));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "maxSatisfying", "minSatisfying" })
    @DisplayName("the selection functions document that they return null without a match")
    void selectionSchemaWhenExtractedThenAllowsNull(String function) {
        assertThat(extractFunctionLibrary(SemVerFunctionLibrary.class).findEntry(function).schema()).contains("null");
    }
}
