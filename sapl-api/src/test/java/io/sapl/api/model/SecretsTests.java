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
package io.sapl.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@DisplayName("Secrets")
class SecretsTests {

    private static final String SECRET_NAME  = "archiveKey";
    private static final String SECRET_VALUE = "miskatonic-restricted-section-7731";

    private static ObjectValue namedSecret() {
        return ObjectValue.builder().put(SECRET_NAME, Value.of(SECRET_VALUE)).build();
    }

    @Nested
    @DisplayName("printed form")
    class PrintedForm {

        static Stream<Arguments> printedForms() {
            return Stream.of(arguments("no secrets", Secrets.NONE, "NO SECRETS", true),
                    arguments("an empty secrets object", new Secrets(Value.EMPTY_OBJECT), "NO SECRETS", true),
                    arguments("a named secret", new Secrets(namedSecret()), "SECRETS REDACTED", false));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("printedForms")
        @DisplayName("tells only whether there are secrets, never a name or a value")
        void whenPrintedThenOnlyTellsWhetherThereAreSecrets(String description, Secrets secrets, String expected,
                boolean empty) {
            assertThat(secrets).hasToString(expected).satisfies(
                    printed -> assertThat(printed.toString()).doesNotContain(SECRET_NAME).doesNotContain(SECRET_VALUE))
                    .satisfies(s -> assertThat(s.isEmpty()).isEqualTo(empty));
        }
    }

    @Nested
    @DisplayName("access by the policy information point")
    class Access {

        @Test
        @DisplayName("exposes exactly the named secrets it was given")
        void whenExposedThenReturnsTheGivenSecrets() {
            assertThat(new Secrets(namedSecret()).expose()).isEqualTo(namedSecret());
        }

        @Test
        @DisplayName("refuses a missing secrets object")
        void whenSecretsObjectIsMissingThenConstructionIsRefused() {
            assertThatThrownBy(() -> new Secrets(null)).isInstanceOf(NullPointerException.class);
        }
    }

    @Nested
    @DisplayName("equality")
    class Equality {

        @Test
        @DisplayName("equal named secrets give equal secrets with equal hash codes")
        void whenNamedSecretsAreEqualThenSecretsAreEqual() {
            assertThat(new Secrets(namedSecret())).isEqualTo(new Secrets(namedSecret()))
                    .hasSameHashCodeAs(new Secrets(namedSecret()));
        }

        @Test
        @DisplayName("different named secrets give different secrets")
        void whenNamedSecretsDifferThenSecretsDiffer() {
            assertThat(new Secrets(namedSecret())).isNotEqualTo(Secrets.NONE);
        }
    }
}
