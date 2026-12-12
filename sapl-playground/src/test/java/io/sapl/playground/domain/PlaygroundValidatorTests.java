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
package io.sapl.playground.domain;

import io.sapl.playground.domain.ValidationResult.Severity;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("PlaygroundValidator")
class PlaygroundValidatorTests {

    private final PlaygroundValidator validator = new PlaygroundValidator();

    @Nested
    @DisplayName("Null input handling")
    class NullInputHandling {

        @Test
        @DisplayName("validateVariablesJson(null) returns an error result without throwing")
        void whenVariablesJsonIsNullThenReturnsErrorResultWithoutThrowing() {
            val resultHolder = new ValidationResult[1];
            assertThatCode(() -> resultHolder[0] = validator.validateVariablesJson(null)).doesNotThrowAnyException();
            assertThat(resultHolder[0]).satisfies(result -> {
                assertThat(result.isValid()).isFalse();
                assertThat(result.severity()).isEqualTo(Severity.ERROR);
            });
        }

        @Test
        @DisplayName("validateAuthorizationSubscription(null) returns an error result without throwing")
        void whenAuthorizationSubscriptionIsNullThenReturnsErrorResultWithoutThrowing() {
            val resultHolder = new ValidationResult[1];
            assertThatCode(() -> resultHolder[0] = validator.validateAuthorizationSubscription(null))
                    .doesNotThrowAnyException();
            assertThat(resultHolder[0]).satisfies(result -> {
                assertThat(result.isValid()).isFalse();
                assertThat(result.severity()).isEqualTo(Severity.ERROR);
            });
        }
    }

    @Nested
    @DisplayName("JSON outside the value model")
    class JsonOutsideTheValueModel {

        @ParameterizedTest(name = "{0}")
        @MethodSource("inadmissibleJson")
        @DisplayName("variables the playground cannot read are invalid")
        void whenVariablesAreInadmissibleThenInvalid(String description, String json) {
            assertThat(validator.validateVariablesJson("{\"a\":%s}".formatted(json)).isValid()).isFalse();
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("inadmissibleJson")
        @DisplayName("an authorization subscription the playground cannot read is invalid")
        void whenSubscriptionIsInadmissibleThenInvalid(String description, String json) {
            val subscription = "{\"subject\":%s,\"action\":\"read\",\"resource\":\"doc\"}".formatted(json);
            assertThat(validator.validateAuthorizationSubscription(subscription).isValid()).isFalse();
        }

        static Stream<Arguments> inadmissibleJson() {
            return Stream.of(arguments("number outside the value model", "1E-1001"),
                    arguments("nested number outside the value model", "[{\"b\":1E2000}]"),
                    arguments("unpaired surrogate", "\"\\uD83D\""));
        }
    }

    @Nested
    @DisplayName("JSON of the value model")
    class JsonOfTheValueModel {

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("variables are valid if and only if they are an object with valid names")
        void whenVariablesAreJsonThenJudgedByShapeAndNames(String json, boolean valid) {
            assertThat(validator.validateVariablesJson(json).isValid()).isEqualTo(valid);
        }

        static Stream<Arguments> whenVariablesAreJsonThenJudgedByShapeAndNames() {
            return Stream.of(arguments("{}", true), arguments("{\"a\":1E-1000}", true), arguments("{\"3rd\":1}", false),
                    arguments("{\"subject\":1}", false), arguments("{\"environment\":1}", false),
                    arguments("[1]", false), arguments("{\"a\":", false), arguments("", false));
        }

        @MethodSource
        @ParameterizedTest(name = "{0}")
        @DisplayName("an authorization subscription is valid if and only if it names subject, action and resource")
        void whenSubscriptionIsJsonThenJudgedByItsFields(String json, boolean valid) {
            assertThat(validator.validateAuthorizationSubscription(json).isValid()).isEqualTo(valid);
        }

        static Stream<Arguments> whenSubscriptionIsJsonThenJudgedByItsFields() {
            return Stream.of(arguments("{\"subject\":1,\"action\":null,\"resource\":[]}", true),
                    arguments("{\"subject\":1,\"action\":2}", false), arguments("null", false));
        }
    }
}
