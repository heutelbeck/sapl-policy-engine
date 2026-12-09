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
package io.sapl.node.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.node.SaplNodeProperties;
import lombok.val;

@DisplayName("DefaultBlockingTenantResolver")
class DefaultBlockingTenantResolverTests {

    private static final String NODE_DEFAULT_PDP_ID = "fallback";

    private SaplNodeProperties properties;

    @BeforeEach
    void setUp() {
        properties = new SaplNodeProperties();
        properties.setDefaultPdpId(NODE_DEFAULT_PDP_ID);
    }

    @NullSource
    @ValueSource(strings = { "", " " })
    @ParameterizedTest(name = "extracted PDP id [{0}]")
    @DisplayName("resolves a request whose authentication names no PDP id to the default PDP id of the node")
    void whenAuthenticationNamesNoPdpIdThenTheDefaultPdpIdOfTheNode(String extracted) {
        val resolver = new DefaultBlockingTenantResolver(authentication -> extracted, properties);

        assertThat(resolver.resolve()).isEqualTo(NODE_DEFAULT_PDP_ID);
    }

    @Test
    @DisplayName("resolves a request to the PDP id its authentication names")
    void whenAuthenticationNamesAPdpIdThenThatPdpId() {
        val resolver = new DefaultBlockingTenantResolver(authentication -> "alpha", properties);

        assertThat(resolver.resolve()).isEqualTo("alpha");
    }
}
