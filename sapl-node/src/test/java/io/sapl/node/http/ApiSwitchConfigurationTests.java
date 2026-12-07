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
package io.sapl.node.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.attributeapi.attributes.controller.AttributeApiController;
import io.sapl.node.NodeApis;
import io.sapl.node.http.openidauthz.OpenIdAuthorizationApiController;

@DisplayName("The controllers of an API that is off")
class ApiSwitchConfigurationTests {

    @MethodSource("apis")
    @ParameterizedTest(name = "{0}: {1} get no request mappings")
    @DisplayName("get no request mappings, and those of an API that is on keep theirs")
    void whenApiIsOffThenItsControllerIsNotMapped(NodeApis apis, Set<Class<?>> unmapped) {
        assertThat(ApiSwitchConfiguration.disabledControllers(apis)).isEqualTo(unmapped);
    }

    static Stream<Arguments> apis() {
        return Stream.of(arguments(new NodeApis(true, true, true, true), Set.of()),
                arguments(new NodeApis(true, false, true, true), Set.of(OpenIdAuthorizationApiController.class)),
                arguments(new NodeApis(true, true, true, false), Set.of(AttributeApiController.class)),
                arguments(new NodeApis(false, false, false, false),
                        Set.of(OpenIdAuthorizationApiController.class, AttributeApiController.class)));
    }
}
