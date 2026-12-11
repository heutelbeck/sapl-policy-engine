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
package io.sapl.pip.geo.traccar;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.stream.Streams;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.attributes.http.BlockingWebClient;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint.ERROR_INSECURE_SCHEME;
import static io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint.ERROR_TRACCAR_CONFIG_UNDEFINED;
import static io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint.ERROR_TRACCAR_CREDENTIALS_MISSING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * The variable {@code traccar} and the settings {@code allowInsecureTransport}
 * and {@code username} had other names once. A configuration that still uses
 * one of those is read as if it did not name the setting.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Traccar names of settings")
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TraccarSettingNamesTests {

    private static final String TOKEN = """
            {"traccar":{"token":"TOKEN"}}""";

    @Mock
    private BlockingWebClient mockWebClient;

    // The configuration stands under both names of the variable, so that a case
    // tells the name of one setting apart from the name of the variable.
    private static String underBothNamesOfTheVariable(String traccarConfig) {
        return """
                {"traccar":%s,"TRACCAR_CONFIG":%s}""".formatted(traccarConfig, traccarConfig);
    }

    static List<Arguments> configurationsWithFormerNames() {
        return List.of(arguments("the variable TRACCAR_CONFIG", """
                {"TRACCAR_CONFIG":{"baseUrl":"http://localhost:8082","allowInsecureHttp":true}}""", """
                {"traccar":{"userName":"u","password":"p"}}""", Value.error(ERROR_TRACCAR_CONFIG_UNDEFINED)),
                arguments("allowInsecureHttp", underBothNamesOfTheVariable("""
                        {"baseUrl":"http://localhost:8082","allowInsecureHttp":true}"""), TOKEN,
                        Value.error(ERROR_INSECURE_SCHEME, "default")),
                arguments("userName in the credentials without a name", underBothNamesOfTheVariable("""
                        {"baseUrl":"https://traccar.example.com"}"""), """
                        {"traccar":{"userName":"u","password":"p"}}""", Value.error(ERROR_TRACCAR_CREDENTIALS_MISSING)),
                arguments("userName in the credentials of the server", underBothNamesOfTheVariable("""
                        {"servers":[{"name":"default","baseUrl":"https://traccar.example.com"}]}"""), """
                        {"traccar":{"default":{"userName":"u","password":"p"}}}""",
                        Value.error(ERROR_TRACCAR_CREDENTIALS_MISSING)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("configurationsWithFormerNames")
    @DisplayName("when a setting has its former name then the attribute is the error of a configuration without that setting and no request is sent")
    void whenSettingHasItsFormerNameThenAttributeIsErrorOfConfigurationWithoutThatSetting(String formerName,
            String variables, String pdpSecrets, Value error) {
        lenient().when(mockWebClient.httpRequest(any(), any())).thenAnswer(invocation -> Streams.just(json("{}")));
        val pip = new TraccarPolicyInformationPoint(mockWebClient);
        val ctx = new AttributeAccessContext((ObjectValue) json(variables), (ObjectValue) json(pdpSecrets),
                Value.EMPTY_OBJECT);

        val values = StreamAssertions.assertThat(pip.server(ctx)).drain();

        assertThat(values).containsExactly(error);
        verifyNoInteractions(mockWebClient);
    }

}
