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
package io.sapl.node.http.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.MockHttpServletRequest;

import com.scalar.maven.webmvc.ScalarWebMvcController;

import lombok.val;

@DisplayName("Scalar page of the API documentation")
class ScalarConfigurationTests {

    private static final String VARIABLE = "scalar.servers[0].variables.region.";

    @Test
    @DisplayName("server variables carry the field names of OpenAPI on every request")
    void whenServerVariablesAreConfiguredThenPageNamesTheirFieldsAsInOpenApi() {
        new ApplicationContextRunner().withUserConfiguration(ScalarConfiguration.class)
                .withPropertyValues("scalar.servers[0].url=https://{region}.example.com", VARIABLE + "default-value=eu",
                        VARIABLE + "description=Region", VARIABLE + "enum-values=eu,us")
                .run(context -> {
                    val controller = context.getBean(ScalarWebMvcController.class);
                    val first = controller.getDocs(new MockHttpServletRequest()).getBody();
                    val second = controller.getDocs(new MockHttpServletRequest()).getBody();

                    assertThat(first)
                            .contains("\"default\":\"eu\"", "\"enum\":[\"eu\",\"us\"]", "\"description\":\"Region\"")
                            .doesNotContain("defaultValue", "enumValues").isEqualTo(second);
                });
    }

    @Test
    @DisplayName("a server without variables is passed on to the page")
    void whenServerHasNoVariablesThenPageCarriesServer() {
        new ApplicationContextRunner().withUserConfiguration(ScalarConfiguration.class)
                .withPropertyValues("scalar.servers[0].url=https://pdp.example.com")
                .run(context -> assertThat(
                        context.getBean(ScalarWebMvcController.class).getDocs(new MockHttpServletRequest()).getBody())
                        .contains("https://pdp.example.com"));
    }

    @Test
    @DisplayName("the packaged configuration offers neither the AI assistant nor links to third-party AI applications")
    void whenPackagedConfigurationIsUsedThenPageOffersNoAiAssistantAndNoLinksToAiApplications() {
        new ApplicationContextRunner().withUserConfiguration(ScalarConfiguration.class)
                .withPropertyValues("spring.config.location=file:./src/main/resources/application.yml")
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .run(context -> assertThat(
                        context.getBean(ScalarWebMvcController.class).getDocs(new MockHttpServletRequest()).getBody())
                        .contains("\"agent\":{\"disabled\":true}", "\"hideOpenInAiLinks\":true"));
    }
}
