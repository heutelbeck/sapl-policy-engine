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
package io.sapl.attributeapi.auth;

import io.sapl.attributeapi.auth.AttributeApiSecurityProperties.UserEntry;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import static io.sapl.attributeapi.auth.AttributeApiSecurityProperties.ERROR_DUPLICATE_API_KEY_ID;
import static io.sapl.attributeapi.auth.AttributeApiSecurityProperties.ERROR_KEY_IS_NOT_ENCODED;
import static io.sapl.attributeapi.auth.AttributeApiSecurityProperties.ERROR_MISSING_API_KEY_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class AttributeApiSecurityPropertiesTests {

    private static UserEntry userWith(String id, String apiKeyId, String apiKey) {
        val user = new UserEntry();
        user.setId(id);
        user.setApiKeyId(apiKeyId);
        user.setApiKey(apiKey);
        return user;
    }

    @Nested
    class AfterPropertiesSetTests {

        @Test
        @DisplayName("A duplicate api key id lets the server startup fail")
        void whenApiKeyIdIsDuplicateThenStartupFails() {
            val user1 = userWith("user-1", "duplicate", "$argon2id$...");
            val user2 = userWith("user-2", "duplicate", "$argon2id$...");

            val properties = new AttributeApiSecurityProperties();
            properties.setUsers(List.of(user1, user2));

            assertThatThrownBy(properties::afterPropertiesSet).isInstanceOf(IllegalStateException.class)
                    .hasMessage(ERROR_DUPLICATE_API_KEY_ID.formatted("duplicate"));
        }

        @Test
        @DisplayName("A user without a valid api key will be ignored on server startup")
        void whenUserHasNoApiKeyThenUserIsIgnored() {
            val user = userWith("user-1", null, null);

            val properties = new AttributeApiSecurityProperties();
            properties.setUsers(List.of(user));
            properties.afterPropertiesSet();

            assertThat(properties.getApiKeyIdIndex()).isEmpty();
        }

        @Test
        @DisplayName("When a user has a valid key then it is included in the generated list of users on startup")
        void whenConfigurationIsValidThenUserIsInIndexList() {
            val users = List.of(userWith("user-1", "id1", "$argon2id$..."), userWith("user-2", "id2", "{bcrypt}x"),
                    userWith("user-3", "id3", "$argon2i$x"), userWith("user-4", "id4", "$argon2d$x"));

            val properties = new AttributeApiSecurityProperties();
            properties.setUsers(users);
            properties.afterPropertiesSet();

            assertThat(properties.getApiKeyIdIndex()).hasSize(4).containsValues(users.toArray(UserEntry[]::new));
        }

        @MethodSource("invalidPdpIds")
        @ParameterizedTest(name = "{0}")
        @DisplayName("When a pdp id is null or too long then reject it")
        void whenPdpIdIsNullOrTooLongThenRejectIt(String description, String pdpId) {
            assertThat(AttributeApiSecurityProperties.isValidPdpId(pdpId)).isFalse();
        }

        static Stream<Arguments> invalidPdpIds() {
            return Stream.of(arguments("null pdp id", null), arguments("pdp id too long", "a".repeat(256)));
        }

        @ParameterizedTest(name = "apiKeyId={0}, apiKey={1}")
        @CsvSource(nullValues = "null", value = { "null,         $argon2id$...,      true",
                "' ',          $argon2id$...,      true", "cleartextKey, this-is-cleartext, false",
                "''          , $argon2id$...,      true", "id1         , $2a$10$abc,        false",
                "id1         , argon2id$x,        false" })
        @DisplayName("An invalid api key throws an exception and lets the startup fail")
        void whenApiKeyConfigurationIsInvalidThenStartupFails(String apiKeyId, String apiKey, boolean apiKeyIdMissing) {
            val properties = new AttributeApiSecurityProperties();
            properties.setUsers(List.of(userWith("user-1", apiKeyId, apiKey)));
            val expectedMessage = apiKeyIdMissing ? ERROR_MISSING_API_KEY_ID : ERROR_KEY_IS_NOT_ENCODED;

            assertThatThrownBy(properties::afterPropertiesSet).isInstanceOf(IllegalStateException.class)
                    .hasMessage(expectedMessage.formatted("user-1"));
        }
    }
}
