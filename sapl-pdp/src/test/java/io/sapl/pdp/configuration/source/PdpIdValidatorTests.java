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
package io.sapl.pdp.configuration.source;

import io.sapl.api.pdp.StreamingPolicyDecisionPoint;
import io.sapl.pdp.configuration.PDPConfigurationException;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;

import static io.sapl.pdp.configuration.source.PdpIdValidator.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("PdpIdValidator")
class PdpIdValidatorTests {

    @NullAndEmptySource
    @ParameterizedTest(name = "[{index}] {0}")
    @DisplayName("when validate pdp id with null or empty then throws exception")
    void whenValidatePdpIdWithNullOrEmptyThenThrowsException(String pdpId) {
        assertThatThrownBy(() -> validatePdpId(pdpId)).isInstanceOf(PDPConfigurationException.class)
                .hasMessage(ERROR_PDP_ID_NULL_OR_EMPTY);
    }

    @Test
    @DisplayName("when validate pdp id exceeds max length then throws exception")
    void whenValidatePdpIdExceedsMaxLengthThenThrowsException() {
        val longId = "a".repeat(PdpIdValidator.MAX_PDP_ID_LENGTH + 1);

        assertThatThrownBy(() -> validatePdpId(longId)).isInstanceOf(PDPConfigurationException.class)
                .hasMessage(ERROR_PDP_ID_EXCEEDS_MAX_LENGTH.formatted(MAX_PDP_ID_LENGTH));
    }

    @Test
    @DisplayName("when validate pdp id at max length then succeeds")
    void whenValidatePdpIdAtMaxLengthThenSucceeds() {
        val maxLengthId = "a".repeat(PdpIdValidator.MAX_PDP_ID_LENGTH);

        validatePdpId(maxLengthId);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "invalid id", "invalid/id", "invalid\\id", "invalid:id", "invalid*id", "invalid?id",
            "invalid<id", "invalid>id", "invalid|id", "invalid\"id", "invalid'id", "invalid@id", "invalid#id",
            "invalid$id", "invalid%id", "invalid^id", "invalid&id", "invalid(id", "invalid)id", "invalid+id",
            "invalid=id", "invalid[id", "invalid]id", "invalid{id", "invalid}id", "invalid,id", "invalid;id",
            "invalid`id", "invalid~id", "invalid!id" })
    @DisplayName("when validate pdp id with invalid characters then throws exception")
    void whenValidatePdpIdWithInvalidCharactersThenThrowsException(String pdpId) {
        assertThatThrownBy(() -> validatePdpId(pdpId)).isInstanceOf(PDPConfigurationException.class)
                .hasMessage(ERROR_PDP_ID_INVALID_CHARACTERS);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "valid-id", "valid_id", "valid.id", "ValidId", "VALID_ID", "valid123", "123valid", "a",
            "A", "0", "my-pdp-security", "tenant_a.production", "v1.0.0-beta", "PDP-2024-01" })
    @DisplayName("when validate pdp id with valid characters then succeeds")
    void whenValidatePdpIdWithValidCharactersThenSucceeds(String pdpId) {
        validatePdpId(pdpId);
    }

    @NullAndEmptySource
    @ParameterizedTest(name = "[{index}] {0}")
    @DisplayName("when is valid pdp id with null or empty then returns false")
    void whenIsValidPdpIdWithNullOrEmptyThenReturnsFalse(String pdpId) {
        assertThat(isValidPdpId(pdpId)).isFalse();
    }

    @Test
    @DisplayName("when is valid pdp id exceeds max length then returns false")
    void whenIsValidPdpIdExceedsMaxLengthThenReturnsFalse() {
        val longId = "a".repeat(PdpIdValidator.MAX_PDP_ID_LENGTH + 1);

        assertThat(isValidPdpId(longId)).isFalse();
    }

    @Test
    @DisplayName("when is valid pdp id at max length then returns true")
    void whenIsValidPdpIdAtMaxLengthThenReturnsTrue() {
        val maxLengthId = "a".repeat(PdpIdValidator.MAX_PDP_ID_LENGTH);

        assertThat(isValidPdpId(maxLengthId)).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidPdpIdCases")
    @DisplayName("when is valid pdp id with invalid characters then returns false")
    void whenIsValidPdpIdWithInvalidCharactersThenReturnsFalse(String pdpId, String description) {
        assertThat(isValidPdpId(pdpId)).as("PDP ID with %s should be invalid", description).isFalse();
    }

    static Stream<Arguments> invalidPdpIdCases() {
        return Stream.of(arguments("invalid id", "space"), arguments("invalid/id", "slash"),
                arguments("invalid\\id", "backslash"), arguments("invalid:id", "colon"),
                arguments("../traversal", "path traversal"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validPdpIdCases")
    @DisplayName("when is valid pdp id with valid characters then returns true")
    void whenIsValidPdpIdWithValidCharactersThenReturnsTrue(String pdpId, String description) {
        assertThat(isValidPdpId(pdpId)).as("PDP ID with %s should be valid", description).isTrue();
    }

    static Stream<Arguments> validPdpIdCases() {
        return Stream.of(arguments("default", "default value"), arguments("my-pdp", "hyphen"),
                arguments("my_pdp", "underscore"), arguments("my.pdp", "dot"),
                arguments("MyPdp123", "mixed alphanumeric"));
    }

    @ParameterizedTest(name = "\"{0}\" is refused")
    @ValueSource(strings = { "", "a:b", "a b", "{a}", "a/b", "ä", "a\u0000b" })
    @DisplayName("when require valid pdp id with an invalid pdp id then refused as an invalid argument")
    void whenRequireValidPdpIdWithInvalidPdpIdThenIllegalArgument(String pdpId) {
        assertThatThrownBy(() -> requireValidPdpId(pdpId)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ERROR_INVALID_PDP_ID.formatted(MAX_PDP_ID_LENGTH));
    }

    @Test
    @DisplayName("when require valid pdp id with a pdp id exceeding max length then refused as an invalid argument")
    void whenRequireValidPdpIdExceedingMaxLengthThenIllegalArgument() {
        val tooLong = "a".repeat(MAX_PDP_ID_LENGTH + 1);

        assertThatThrownBy(() -> requireValidPdpId(tooLong)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ERROR_INVALID_PDP_ID.formatted(MAX_PDP_ID_LENGTH));
    }

    @Test
    @DisplayName("when require valid pdp id with a pdp id of max length then returns it")
    void whenRequireValidPdpIdAtMaxLengthThenReturnsIt() {
        val longest = "a".repeat(MAX_PDP_ID_LENGTH);

        assertThat(requireValidPdpId(longest)).isEqualTo(longest);
    }

    @Test
    @DisplayName("when default pdp id constant then is valid")
    void whenDefaultPdpIdConstantThenIsValid() {
        assertThat(isValidPdpId(StreamingPolicyDecisionPoint.DEFAULT_PDP_ID)).isTrue();
    }

    @Test
    @DisplayName("when resolve home folder with tilde path then resolves to user home")
    void whenResolveHomeFolderWithTildePathThenResolvesToUserHome() {
        val userHome = System.getProperty("user.home");
        val result   = resolveHomeFolderIfPresent("~/sapl");

        assertThat(result).isEqualTo(Paths.get(userHome, "sapl"));
    }

    @Test
    @DisplayName("when resolve home folder with tilde nested path then resolves to user home")
    void whenResolveHomeFolderWithTildeNestedPathThenResolvesToUserHome() {
        val userHome = System.getProperty("user.home");
        val result   = resolveHomeFolderIfPresent("~/policies/production");

        assertThat(result).isEqualTo(Paths.get(userHome, "policies", "production"));
    }

    @Test
    @DisplayName("when resolve home folder with forward slashes then normalizes to system separator")
    void whenResolveHomeFolderWithForwardSlashesThenNormalizesToSystemSeparator() {
        val userHome = System.getProperty("user.home");
        val result   = resolveHomeFolderIfPresent("~/path/to/policies");

        assertThat(result).isEqualTo(Paths.get(userHome, "path", "to", "policies"));
    }

    @Test
    @DisplayName("when resolve home folder with absolute path then returns unchanged")
    void whenResolveHomeFolderWithAbsolutePathThenReturnsUnchanged() {
        val absolutePath = "/var/data/policies";
        val result       = resolveHomeFolderIfPresent(absolutePath);

        assertThat(result).isEqualTo(Paths.get(absolutePath.replace("/", File.separator)));
    }

    @Test
    @DisplayName("when resolve home folder with relative path then returns unchanged")
    void whenResolveHomeFolderWithRelativePathThenReturnsUnchanged() {
        val relativePath = "policies/sapl";
        val result       = resolveHomeFolderIfPresent(relativePath);

        assertThat(result).isEqualTo(Paths.get(relativePath.replace("/", File.separator)));
    }

    @Test
    @DisplayName("when resolve home folder with tilde not at start then returns unchanged")
    void whenResolveHomeFolderWithTildeNotAtStartThenReturnsUnchanged() {
        val pathWithTilde = "data/~user/policies";
        val result        = resolveHomeFolderIfPresent(pathWithTilde);

        assertThat(result).isEqualTo(Paths.get(pathWithTilde.replace("/", File.separator)));
    }

    @Test
    @DisplayName("when resolve home folder with tilde only then returns unchanged")
    void whenResolveHomeFolderWithTildeOnlyThenReturnsUnchanged() {
        val result = resolveHomeFolderIfPresent("~");

        assertThat(result).isEqualTo(Paths.get("~"));
    }

    @Test
    @DisplayName("when resolve home folder with path object then resolves correctly")
    void whenResolveHomeFolderWithPathObjectThenResolvesCorrectly() {
        val userHome = System.getProperty("user.home");
        val tilePath = Path.of("~", "sapl");
        val result   = resolveHomeFolderIfPresent(tilePath);

        assertThat(result).isEqualTo(Paths.get(userHome, "sapl"));
    }

}
