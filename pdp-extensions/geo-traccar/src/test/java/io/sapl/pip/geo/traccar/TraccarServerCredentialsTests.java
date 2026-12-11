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

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.attributes.http.BlockingWebClient;
import lombok.val;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint.ERROR_TRACCAR_CREDENTIALS_MISSING;
import static io.sapl.pip.geo.traccar.TraccarRequestRecorder.request;
import static io.sapl.pip.geo.traccar.TraccarTestContexts.context;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Which credentials a server gets: those the operator stored for it in the
 * secrets of the PDP, and those of no other server. A policy chooses the
 * server by its name.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
@DisplayName("Traccar credentials of a server")
class TraccarServerCredentialsTests {

    private static final String ANSWER = """
            {"ok":true}""";

    private final TraccarPolicyInformationPoint pip = new TraccarPolicyInformationPoint(
            BlockingWebClient.withDefaults(JsonMapper.builder().build()));

    private TraccarRequestRecorder prod;
    private TraccarRequestRecorder lab;

    @BeforeEach
    void startServers() throws IOException {
        prod = new TraccarRequestRecorder(ANSWER);
        lab  = new TraccarRequestRecorder(ANSWER);
    }

    @AfterEach
    void stopServers() {
        prod.close();
        lab.close();
    }

    private String serversWithDefaultProd() {
        return """
                {\
                    "defaultServerName": "prod",\
                    "servers": [\
                        { "name": "prod", "baseUrl": "%s", "allowInsecureTransport": true },\
                        { "name": "lab",  "baseUrl": "%s", "allowInsecureTransport": true }\
                    ]\
                }""".formatted(prod.baseUrl(), lab.baseUrl());
    }

    private List<Value> serverAttributeOf(String serverName, String secrets) {
        val ctx = context(serversWithDefaultProd(), secrets);
        if (serverName == null) {
            return StreamAssertions.assertThat(pip.server(ctx)).drain();
        }
        return StreamAssertions.assertThat(pip.server(ctx, Value.of(serverName))).drain();
    }

    static List<Arguments> credentialsThatAreNotThoseOfTheServer() {
        return List.of(arguments("a token without a name", """
                {"traccar":{"token":"TFLAT"}}"""),
                arguments("a token without a name beside the token of the default server", """
                        {"traccar":{"token":"TFLAT","prod":{"token":"TPROD"}}}"""),
                arguments("a user name and a password without a name", """
                        {"traccar":{"username":"u","password":"PFLAT","prod":{"token":"TPROD"}}}"""),
                arguments("an entry of the server that is a text", """
                        {"traccar":{"token":"TFLAT","lab":"x"}}"""),
                arguments("an entry of the server that is null", """
                        {"traccar":{"token":"TFLAT","lab":null}}"""), arguments("an empty entry of the server", """
                        {"traccar":{"token":"TFLAT","lab":{}}}"""),
                arguments("only the token of the default server", """
                        {"traccar":{"prod":{"token":"TPROD"}}}"""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("credentialsThatAreNotThoseOfTheServer")
    @DisplayName("when a server that is not the default server has no credentials of its own then the attribute is an error and no server is asked")
    void whenServerThatIsNotDefaultHasNoCredentialsOfItsOwnThenAttributeIsErrorAndNoServerIsAsked(String description,
            String secrets) {
        val values = serverAttributeOf("lab", secrets);

        assertThat(values).containsExactly(Value.error(ERROR_TRACCAR_CREDENTIALS_MISSING));
        assertThat(prod.requests()).isEmpty();
        assertThat(lab.requests()).isEmpty();
    }

    static List<Arguments> credentialsOfTheDefaultServer() {
        return List.of(arguments("a token without a name for no server name", null, """
                {"traccar":{"token":"TFLAT"}}""", "Bearer TFLAT"),
                arguments("a token without a name for the name of the default server", "prod", """
                        {"traccar":{"token":"TFLAT"}}""", "Bearer TFLAT"),
                arguments("a user name and a password without a name", null, """
                        {"traccar":{"username":"u","password":"PFLAT"}}""", "Basic dTpQRkxBVA=="),
                arguments("its own token beside a token without a name", null, """
                        {"traccar":{"token":"TFLAT","prod":{"token":"TPROD"}}}""", "Bearer TPROD"),
                arguments("an entry that is a text beside a token without a name", "prod", """
                        {"traccar":{"token":"TFLAT","prod":"x"}}""", "Bearer TFLAT"),
                arguments("a token with characters a URL would have to encode", "prod", """
                        {"traccar":{"prod":{"token":"a b&c=d/e+f%g#h"}}}""", "Bearer a b&c=d/e+f%g#h"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("credentialsOfTheDefaultServer")
    @DisplayName("when the default server is asked then it gets its own credentials or else those without a name, in the Authorization header")
    void whenDefaultServerIsAskedThenItGetsItsOwnCredentialsOrElseThoseWithoutName(String description,
            String serverName, String secrets, String authorization) {
        val values = serverAttributeOf(serverName, secrets);

        assertThat(values).containsExactly(json(ANSWER));
        assertThat(prod.requests()).containsExactly(request("GET", "/api/server", authorization));
        assertThat(lab.requests()).isEmpty();
    }

    static List<Arguments> credentialsOfAnotherServer() {
        return List.of(arguments("a token", """
                {"traccar":{"prod":{"token":"TPROD"},"lab":{"token":"TLAB"}}}""", "Bearer TLAB"),
                arguments("a user name and a password", """
                        {"traccar":{"token":"TFLAT","lab":{"username":"u","password":"p"}}}""", "Basic dTpw"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("credentialsOfAnotherServer")
    @DisplayName("when a server that is not the default server has credentials of its own then it is asked with them")
    void whenServerThatIsNotDefaultHasCredentialsOfItsOwnThenItIsAskedWithThem(String description, String secrets,
            String authorization) {
        val values = serverAttributeOf("lab", secrets);

        assertThat(values).containsExactly(json(ANSWER));
        assertThat(lab.requests()).containsExactly(request("GET", "/api/server", authorization));
        assertThat(prod.requests()).isEmpty();
    }

    static List<Arguments> tokensThatAreNoHeaderValue() {
        return List.of(arguments("a line break and a header", "TOKEN\r\nHost: evil.example"),
                arguments("a line feed", "TOKEN\nX"), arguments("a NUL", "TOKEN\0"),
                arguments("a character above U+00FF", "TOKEN\u20ac"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tokensThatAreNoHeaderValue")
    @DisplayName("when a token cannot be a header value then the attribute is an error that does not repeat it and no server is asked")
    void whenTokenCannotBeHeaderValueThenAttributeIsErrorThatDoesNotRepeatItAndNoServerIsAsked(String description,
            String token) {
        val secrets = ObjectValue.builder().put("traccar", ObjectValue.builder().put("token", Value.of(token)).build())
                .build();
        val ctx     = context((ObjectValue) json(serversWithDefaultProd()), secrets);

        val values = StreamAssertions.assertThat(pip.devices(ctx)).drain();

        assertThat(values).singleElement().isInstanceOf(ErrorValue.class)
                .satisfies(error -> assertThat(error.toString()).doesNotContain("TOKEN"));
        assertThat(prod.requests()).isEmpty();
    }

}
