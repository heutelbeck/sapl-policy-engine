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
package io.sapl.node;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import io.sapl.node.SaplNodeProperties.UserEntry;
import io.sapl.node.boot.SaplStartupConfigurationException;
import lombok.val;

@DisplayName("SaplNodeProperties")
class SaplNodePropertiesTests {

    @Test
    @DisplayName("every authentication mode defaults to disabled so the node fails closed")
    void whenConstructedThenAllAuthenticationModesDefaultToDisabled() {
        var properties = new SaplNodeProperties();

        assertThat(properties).satisfies(p -> {
            assertThat(p.isAllowNoAuth()).isFalse();
            assertThat(p.isAllowBasicAuth()).isFalse();
            assertThat(p.isAllowApiKeyAuth()).isFalse();
            assertThat(p.isAllowOauth2Auth()).isFalse();
        });
    }

    @Nested
    @DisplayName("pdpId normalization")
    class PdpIdNormalizationTests {

        @Test
        @DisplayName("normalizes missing pdpId to defaultPdpId when rejectOnMissingPdpId is false")
        void whenRejectDisabledAndPdpIdMissingThenNormalizesToDefault() {
            var properties = new SaplNodeProperties();
            properties.setRejectOnMissingPdpId(false);
            properties.setDefaultPdpId("fallback");

            var user = createUserEntry("user-1", null);
            properties.setUsers(List.of(user));
            properties.afterPropertiesSet();

            assertThat(properties.getUsers().getFirst().getPdpId()).isEqualTo("fallback");
        }

        @Test
        @DisplayName("normalizes blank pdpId to defaultPdpId when rejectOnMissingPdpId is false")
        void whenRejectDisabledAndPdpIdBlankThenNormalizesToDefault() {
            var properties = new SaplNodeProperties();
            properties.setRejectOnMissingPdpId(false);
            properties.setDefaultPdpId("fallback");

            var user = createUserEntry("user-1", "   ");
            properties.setUsers(List.of(user));
            properties.afterPropertiesSet();

            assertThat(properties.getUsers().getFirst().getPdpId()).isEqualTo("fallback");
        }

        @Test
        @DisplayName("preserves pdpId when explicitly set")
        void whenPdpIdSetThenPreserved() {
            var properties = new SaplNodeProperties();
            properties.setRejectOnMissingPdpId(false);

            var user = createUserEntry("user-1", "production");
            properties.setUsers(List.of(user));
            properties.afterPropertiesSet();

            assertThat(properties.getUsers().getFirst().getPdpId()).isEqualTo("production");
        }

    }

    @Nested
    @DisplayName("pdpId rejection")
    class PdpIdRejectionTests {

        @Test
        @DisplayName("throws on missing pdpId when rejectOnMissingPdpId is true, regardless of setter order")
        void whenRejectEnabledAndPdpIdMissingThenThrows() {
            var properties = new SaplNodeProperties();
            properties.setRejectOnMissingPdpId(true);
            properties.setUsers(List.of(createUserEntry("user-1", null)));

            assertThatThrownBy(properties::afterPropertiesSet).isInstanceOf(IllegalStateException.class)
                    .hasMessage(SaplNodeProperties.ERROR_MISSING_PDP_ID.formatted("user-1"));
        }

        @Test
        @DisplayName("throws on blank pdpId when rejectOnMissingPdpId is true")
        void whenRejectEnabledAndPdpIdBlankThenThrows() {
            var properties = new SaplNodeProperties();
            properties.setRejectOnMissingPdpId(true);
            properties.setUsers(List.of(createUserEntry("user-1", "   ")));

            assertThatThrownBy(properties::afterPropertiesSet).isInstanceOf(IllegalStateException.class)
                    .hasMessage(SaplNodeProperties.ERROR_MISSING_PDP_ID.formatted("user-1"));
        }

        @Test
        @DisplayName("rejection is order-independent: setUsers before setRejectOnMissingPdpId(true) still throws")
        void whenSetUsersFirstAndRejectFlippedTrueThenStillThrows() {
            var properties = new SaplNodeProperties();
            properties.setUsers(List.of(createUserEntry("user-1", null)));
            properties.setRejectOnMissingPdpId(true);

            assertThatThrownBy(properties::afterPropertiesSet).isInstanceOf(IllegalStateException.class)
                    .hasMessage(SaplNodeProperties.ERROR_MISSING_PDP_ID.formatted("user-1"));
        }

    }

    @Nested
    @DisplayName("apiKey requires apiKeyId")
    class ApiKeyIdRequirementTests {

        private static final String VALID_API_KEY = "$argon2id$v=19$m=16384,t=2,p=1$FttHTp38SkUUzUA4cA5Epg$QjzIAdvmNGP0auVlkCDpjrgr2LHeM5ul0BYLr7QKwBM";

        @NullSource
        @ValueSource(strings = { "", "   " })
        @ParameterizedTest(name = "api-key-id = \"{0}\"")
        @DisplayName("throws when a user has an api-key but no usable api-key-id")
        void whenApiKeySetButApiKeyIdMissingThenThrows(String apiKeyId) {
            var user = createUserEntry("api-user", "default");
            user.setApiKey(VALID_API_KEY);
            user.setApiKeyId(apiKeyId);
            var properties = new SaplNodeProperties();
            properties.setUsers(List.of(user));

            assertThatThrownBy(properties::afterPropertiesSet).isInstanceOf(SaplStartupConfigurationException.class)
                    .hasMessage(SaplNodeProperties.ERROR_MISSING_API_KEY_ID.formatted("api-user"));
        }

        @Test
        @DisplayName("accepts a user that has both an api-key and an api-key-id")
        void whenApiKeyAndApiKeyIdSetThenAccepts() {
            var user = createUserEntry("api-user", "default");
            user.setApiKey(VALID_API_KEY);
            user.setApiKeyId("7A7ByyQd6U");
            var properties = new SaplNodeProperties();
            properties.setUsers(List.of(user));

            assertThatCode(properties::afterPropertiesSet).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("accepts a user with no api-key, so the requirement does not affect basic auth")
        void whenUserHasNoApiKeyThenAccepts() {
            var properties = new SaplNodeProperties();
            properties.setUsers(List.of(createUserEntry("basic-user", "default")));

            assertThatCode(properties::afterPropertiesSet).doesNotThrowAnyException();
        }

    }

    @Nested
    @DisplayName("index of the users by api-key-id")
    class ApiKeyIdIndexTests {

        @Test
        @DisplayName("is not a setting, so configuration cannot put a user into it")
        void whenConfigurationNamesTheIndexThenItHoldsNoUser() {
            val configuration = new MapConfigurationPropertySource(
                    Map.of("io.sapl.node.api-key-id-index.7A7ByyQd6U.id", "planted"));

            val properties = new Binder(configuration).bindOrCreate("io.sapl.node", SaplNodeProperties.class);

            assertThat(properties.apiKeyIdIndex()).isEmpty();
        }

    }

    private UserEntry createUserEntry(String id, String pdpId) {
        var entry = new UserEntry();
        entry.setId(id);
        entry.setPdpId(pdpId);
        return entry;
    }

}
