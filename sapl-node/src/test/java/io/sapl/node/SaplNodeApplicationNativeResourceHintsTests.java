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

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;

import lombok.val;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("SaplNodeApplication native resource hints")
class SaplNodeApplicationNativeResourceHintsTests {

    @Test
    @DisplayName("Node version metadata is registered for native images")
    void whenRegisteringNativeResourceHintsThenNodeVersionMetadataIsIncluded() {
        val hints = new RuntimeHints();

        new SaplNodeApplication.NativeResourceHints().registerHints(hints, getClass().getClassLoader());

        assertThat(RuntimeHintsPredicates.resource().forResource("META-INF/sapl-node-version.properties"))
                .accepts(hints);
    }

    @Test
    @DisplayName("the PDP HTTP OpenAPI YAML is registered for native images")
    void whenRegisteringNativeResourceHintsThenPdpHttpOpenApiYamlIsIncluded() {
        val hints = new RuntimeHints();

        new SaplNodeApplication.NativeResourceHints().registerHints(hints, getClass().getClassLoader());

        assertThat(RuntimeHintsPredicates.resource().forResource("static/openapi/pdp-http.yaml")).accepts(hints);
    }

    @Test
    @DisplayName("the Jackson methods Scalar calls by name to write its configuration are registered for native images")
    void whenRegisteringNativeResourceHintsThenJacksonMethodsCalledByScalarAreIncluded() throws Exception {
        val hints = new RuntimeHints();

        new SaplNodeApplication.NativeResourceHints().registerHints(hints, getClass().getClassLoader());

        val mapperType = JsonMapper.class;
        assertThat(List.of(mapperType.getMethod("builder"), JsonMapper.builder().getClass().getMethod("build"),
                mapperType.getMethod("writeValueAsString", Object.class)))
                .allSatisfy(method -> assertThat(RuntimeHintsPredicates.reflection().onMethodInvocation(method))
                        .accepts(hints));
    }

    @MethodSource("scalarTypes")
    @ParameterizedTest(name = "{0}")
    @DisplayName("a type registered for Scalar is a type of the Scalar version in use")
    void whenScalarTypeIsRegisteredThenItExists(String className) {
        assertThatCode(() -> Class.forName(className, false, getClass().getClassLoader())).doesNotThrowAnyException();
    }

    private static List<String> scalarTypes() {
        return SaplNodeApplication.NativeResourceHints.SCALAR_TYPES;
    }
}
