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

import lombok.val;

@DisplayName("Secrets")
class SecretsTests {

    private static final String SECRET_NAME  = "archiveKey";
    private static final String SECRET_VALUE = "miskatonic-restricted-section-7731";

    private static ObjectValue namedSecret() {
        return ObjectValue.builder().put(SECRET_NAME, Value.of(SECRET_VALUE)).build();
    }

    @Nested
    @DisplayName("redacted form for logs")
    class RedactedForm {

        private static final Value REDACTED = Value.of(Secrets.REDACTED_TEXT);

        static Stream<Arguments> redactedForms() {
            val nested   = ObjectValue.builder()
                    .put("http", ObjectValue.builder().put("weather", ObjectValue.builder()
                            .put("headers", ObjectValue.builder().put("Authorization", Value.of("Bearer x")).build())
                            .put("allowedBaseUrls",
                                    ArrayValue.builder().add(Value.of("https://a.example"))
                                            .add(Value.of("https://b.example")).build())
                            .build()).build())
                    .put("retries", Value.of(3)).put("enabled", Value.TRUE).put("unset", Value.NULL).build();
            val redacted = ObjectValue.builder().put("http", ObjectValue.builder().put("weather",
                    ObjectValue.builder().put("headers", ObjectValue.builder().put("Authorization", REDACTED).build())
                            .put("allowedBaseUrls", ArrayValue.builder().add(REDACTED).add(REDACTED).build()).build())
                    .build()).put("retries", REDACTED).put("enabled", REDACTED).put("unset", REDACTED).build();
            return Stream.of(arguments("no secrets", Secrets.NONE, Value.EMPTY_OBJECT, true),
                    arguments("a named secret", new Secrets(namedSecret()),
                            ObjectValue.builder().put(SECRET_NAME, REDACTED).build(), false),
                    arguments("nested secrets of every kind of value", new Secrets(nested), redacted, false));
        }

        @MethodSource("redactedForms")
        @ParameterizedTest(name = "{0}")
        @DisplayName("keeps the structure of the secrets and replaces every value by REDACTED, also in its printed form")
        void whenRedactedThenTheStructureStaysAndEveryValueIsReplaced(String description, Secrets secrets,
                ObjectValue expected, boolean empty) {
            assertThat(secrets).satisfies(s -> assertThat(s.redacted()).isEqualTo(expected))
                    .hasToString(expected.toString())
                    .satisfies(s -> assertThat(s.toString()).doesNotContain(SECRET_VALUE).doesNotContain("Bearer x")
                            .doesNotContain("https://a.example").doesNotContain("3"))
                    .satisfies(s -> assertThat(s.isEmpty()).isEqualTo(empty));
        }

        @Test
        @DisplayName("prints a sealed value as REDACTED too, so that no ciphertext reaches a log")
        void whenAValueIsSealedThenItIsRedactedLikeAnyOther() {
            val sealed = new Secrets(
                    ObjectValue.builder().put(SECRET_NAME, Value.of("ENC[eyJhbGciOiJFQ0RILUVTIn0]")).build());

            assertThat(sealed.toString()).doesNotContain("ENC[").contains(SECRET_NAME).contains(Secrets.REDACTED_TEXT);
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
